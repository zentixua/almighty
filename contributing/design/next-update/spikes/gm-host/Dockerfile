FROM noble-min
COPY ca.crt /usr/local/share/ca-certificates/p.crt
RUN useradd -m gm
COPY node22 /opt/node22
ENV PATH=/opt/node22/bin:/usr/bin:/bin NODE_EXTRA_CA_CERTS=/usr/local/share/ca-certificates/p.crt
COPY host.tgz /tmp/host.tgz
RUN npm install -g --prefix /usr/local /tmp/host.tgz && ln -sf /usr/local/bin/almighty-gm-host /usr/bin/ && npm cache clean --force
USER gm
ENTRYPOINT ["almighty-gm-host"]
