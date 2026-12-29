#!/bin/bash
# Starts llama-server (qwen2.5-3b + embeddings) and a demo Jenkins with the plugin, both on 127.0.0.1 only.
set -u
source ~/venvs/majordome/bin/activate
pkill -x llama-server
sleep 2
cd ~/llama-build/router
~/llama-build/bench-7b/engine/llama-server --host 127.0.0.1 --port 11437 --models-preset presets.ini --models-max 2 \
  > ~/bench-logs/server-demo.log 2>&1 &
for i in $(seq 1 300); do
  curl -sf http://127.0.0.1:11437/health >/dev/null && break
  sleep 1
done
echo "llama-server up"
cd ~/src/MajorDome
exec mvn -o -q hpi:run -Dhost=127.0.0.1 -Dport=8080 -Dspotbugs.skip=true -DskipTests > ~/bench-logs/demo-jenkins.log 2>&1
