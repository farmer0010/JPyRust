# jrm-e2

Follows [Running Workers on a GPU Server](../../docs/GUIDE.md#running-workers-on-a-gpu-server) against a Linux container that stands in for the server: the published JAR from Maven Central, an agent with a token in a file, an SSH tunnel with the guide's options, and a client using `remote(...)`. `tc netem` in the container adds network delay. Results are in [BENCHMARKS.md](../../docs/BENCHMARKS.md#through-an-ssh-tunnel-to-a-linux-server-experiment-e2).

```bash
cd benchmarks/jrm-e2
ssh-keygen -q -t ed25519 -N "" -f key
docker build -t jpyrust-e2 .
docker run -d --name jpr-gpu --cap-add NET_ADMIN -p 127.0.0.1:2222:22 jpyrust-e2
docker exec jpr-gpu ln -sf /opt/java/openjdk/bin/java /usr/bin/java
SSH="ssh -i key -p 2222 -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null you@127.0.0.1"

$SSH 'mkdir -p app/tasks && cd app && curl -fsSLO https://repo1.maven.org/maven2/io/github/farmer0010/jpyrust/4.1.2/jpyrust-4.1.2.jar && umask 077 && openssl rand -hex 24 > ~/.jpyrust-agent-token'
docker cp e2_tasks.py jpr-gpu:/home/you/app/tasks/ && docker exec jpr-gpu chown -R you:you /home/you/app/tasks
# in a second terminal (or tmux): this command keeps running as long as the agent does
$SSH 'cd app && JPYRUST_AGENT_TOKEN=$(cat ~/.jpyrust-agent-token) java -jar jpyrust-4.1.2.jar agent --instance detector --module-dir tasks --workers 2'

$SSH -f -N -o ServerAliveInterval=15 -o ServerAliveCountMax=3 -o ExitOnForwardFailure=yes -L 7075:127.0.0.1:7070
curl -fsSLO https://repo1.maven.org/maven2/io/github/farmer0010/jpyrust/4.1.2/jpyrust-4.1.2.jar
JPYRUST_REMOTE_TOKEN=$($SSH cat .jpyrust-agent-token) java -cp jpyrust-4.1.2.jar E2Client.java nodelay

docker exec jpr-gpu tc qdisc add dev eth0 root netem delay 5ms
JPYRUST_REMOTE_TOKEN=$($SSH cat .jpyrust-agent-token) java -cp jpyrust-4.1.2.jar E2Client.java delay5ms

docker rm -f jpr-gpu
```

The `java` link is needed only because this image sets `PATH` for its entrypoint, which an SSH login does not see; a server with Java installed has it on `PATH` already.
