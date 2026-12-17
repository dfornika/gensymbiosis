#!/usr/bin/env bash
# Bring the app stack up, take it down, or see how it is.
#
#   ./app.sh up [cdk deploy options]     deploy, load the Google secret, wait, check
#   ./app.sh down [cdk destroy options]  destroy (the placeholder takes over)
#   ./app.sh status                      outputs, the running task, health
#   ./app.sh secret                      load the Google secret and restart
#
# The Google client secret is read from GOOGLE_CLIENT_SECRET_FILE (default:
# google-client-secret.txt at the repo root) and only when the stack's secret
# still holds the random value it was made with, so a redeploy of a running
# stack doesn't need the file. The value goes straight from the file to
# Secrets Manager; this script never prints it.
set -euo pipefail

STACK=Gensymbiosis
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
cd "$here"
secret_file=${GOOGLE_CLIENT_SECRET_FILE:-$here/../google-client-secret.txt}

say() { printf '\n== %s\n' "$*"; }

output() {
  aws cloudformation describe-stacks --stack-name "$STACK" \
    --query "Stacks[0].Outputs[?OutputKey=='$1'].OutputValue" --output text
}

stack_exists() {
  aws cloudformation describe-stacks --stack-name "$STACK" >/dev/null 2>&1
}

# A secret the stack made has one version; loading the real value adds one.
secret_loaded() {
  local versions
  versions=$(aws secretsmanager describe-secret --secret-id "$(output GoogleClientSecretName)" \
    --query 'length(keys(VersionIdsToStages))' --output text)
  [ "$versions" -gt 1 ]
}

restart() {
  local cluster service
  cluster=$(output ClusterName)
  service=$(output ServiceName)
  aws ecs update-service --cluster "$cluster" --service "$service" \
    --force-new-deployment --query 'service.serviceName' --output text >/dev/null
  say "Waiting for the new task to be running and healthy (a few minutes)"
  aws ecs wait services-stable --cluster "$cluster" --services "$service"
}

load_secret() {
  if [ ! -f "$secret_file" ]; then
    echo "No Google client secret at $secret_file." >&2
    echo "Save it there (or set GOOGLE_CLIENT_SECRET_FILE) and run: ./app.sh secret" >&2
    echo "Until then the app runs, but Google sign-in fails." >&2
    return 1
  fi
  if [ "$(tail -c1 "$secret_file" | od -An -c | tr -d ' ')" = '\n' ]; then
    echo "$secret_file ends in a newline, which would become part of the secret." >&2
    echo "Remove it (e.g. printf %s \"\$(cat FILE)\" > FILE) and run: ./app.sh secret" >&2
    return 1
  fi
  say "Loading the Google client secret from $secret_file"
  aws secretsmanager put-secret-value --secret-id "$(output GoogleClientSecretName)" \
    --secret-string "file://$secret_file" --query 'Name' --output text >/dev/null
  restart
}

check() {
  local url
  url=$(output Url)
  say "Checking $url/health"
  for _ in $(seq 1 30); do
    if [ "$(curl -s -o /dev/null -w '%{http_code}' "$url/health")" = 200 ]; then
      echo "Up: $url"
      return 0
    fi
    sleep 10
  done
  echo "$url/health isn't answering 200 yet (DNS failover can take a minute or two)." >&2
  return 1
}

status() {
  if ! stack_exists; then
    echo "$STACK isn't deployed; the placeholder is serving the domain."
    return 0
  fi
  aws cloudformation describe-stacks --stack-name "$STACK" \
    --query 'Stacks[0].[StackStatus, LastUpdatedTime || CreationTime]' --output text
  aws cloudformation describe-stacks --stack-name "$STACK" \
    --query "Stacks[0].Outputs[?OutputKey!='GoogleClientSecretName' && OutputKey!='SessionSecretName'].[OutputKey, OutputValue]" \
    --output text
  aws ecs describe-services --cluster "$(output ClusterName)" --services "$(output ServiceName)" \
    --query 'services[0].[status, join(``, [`running `, to_string(runningCount), `/`, to_string(desiredCount)])]' \
    --output text
  if secret_loaded; then echo "Google secret: loaded"; else echo "Google secret: NOT loaded (./app.sh secret)"; fi
  echo "health: $(curl -s -o /dev/null -w '%{http_code}' "$(output Url)/health")"
}

case "${1:-}" in
  up)
    shift
    say "Deploying $STACK"
    npx cdk deploy "$STACK" "$@"
    if secret_loaded; then
      echo "Google secret already loaded."
    else
      load_secret
    fi
    check
    ;;
  down)
    shift
    fs=$(stack_exists && output DataFileSystemId || true)
    npx cdk destroy "$STACK" "$@"
    if [ -n "$fs" ]; then
      echo "Kept file system $fs; dataFileSystemId in cdk.context.json picks it up next time."
    fi
    ;;
  status) status ;;
  secret) load_secret && check ;;
  *)
    sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'
    exit 1
    ;;
esac
