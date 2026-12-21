import torch
from jpyrust import task

torch.manual_seed(0)
torch.set_num_threads(1)
model = torch.nn.Sequential(
    torch.nn.Linear(1024, 4096), torch.nn.ReLU(),
    torch.nn.Linear(4096, 4096), torch.nn.ReLU(),
    torch.nn.Linear(4096, 1024),
).eval()
batch = torch.randn(32, 1024)


@task("MLP")
def mlp(data, args):
    with torch.inference_mode():
        return model(batch).argmax(dim=1).numpy().tobytes()
