FROM eclipse-temurin:17-jre@sha256:7b3f930567d8ba7b2abb76dda6a57a4ee8d626e561358e59913dd10a86284acf
RUN apt-get update && apt-get install -y --no-install-recommends openssh-server iproute2 curl ca-certificates openssl \
    && rm -rf /var/lib/apt/lists/* && mkdir -p /run/sshd \
    && useradd --create-home --shell /bin/bash you
COPY key.pub /home/you/.ssh/authorized_keys
RUN chown -R you:you /home/you/.ssh && chmod 700 /home/you/.ssh && chmod 600 /home/you/.ssh/authorized_keys
CMD ["/usr/sbin/sshd", "-D", "-e"]
