# A gRPC service that echoes raw bytes: no protobuf messages, so neither side needs generated code.
from concurrent import futures

import grpc


def echo(request, context):
    return request


server = grpc.server(futures.ThreadPoolExecutor(max_workers=4),
                     options=[("grpc.max_receive_message_length", 64 * 1024 * 1024)])
server.add_generic_rpc_handlers((grpc.method_handlers_generic_handler(
    "bench.Echo", {"Echo": grpc.unary_unary_rpc_method_handler(echo)}),))
port = server.add_insecure_port("127.0.0.1:0")
server.start()
print(port, flush=True)
server.wait_for_termination()
