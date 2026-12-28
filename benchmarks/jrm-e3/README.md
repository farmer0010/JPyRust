# jrm-e3

Measures `remoteCompression(true)` on a slow link. It reuses the container, agent and tunnel of [jrm-e2](../jrm-e2/README.md), with the client and agent on a JPyRust version that has `remoteCompression`, and limits what the container sends with `tc netem rate`. Results are in [BENCHMARKS.md](../../docs/BENCHMARKS.md#compressing-remote-calls-on-a-slow-link-experiment-e3).

After the jrm-e2 steps up to the tunnel on port 7075 (skip its `delay` step):

```bash
JPYRUST_REMOTE_TOKEN=$($SSH cat .jpyrust-agent-token) java -cp jpyrust-<version>.jar E3Client.java nolimit

docker exec jpr-gpu tc qdisc add dev eth0 root netem rate 50mbit
JPYRUST_REMOTE_TOKEN=$($SSH cat .jpyrust-agent-token) java -cp jpyrust-<version>.jar E3Client.java 50mbit

docker exec jpr-gpu tc qdisc change dev eth0 root netem rate 10mbit
JPYRUST_REMOTE_TOKEN=$($SSH cat .jpyrust-agent-token) java -cp jpyrust-<version>.jar E3Client.java 10mbit
```

Each line is the median of ten `ECHO` calls of 1 MB, with compression off and on, on the same tunnel.
