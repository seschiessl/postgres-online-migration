#!/usr/bin/env bash
# Lets Argo CD read this private repository: creates an SSH key pair, puts the private key
# into a secret in the cluster, and prints the public key, which becomes the read-only
# deploy key of the repository (tf-github, config/this.tfvars, deploy_keys).
#
# The private key exists only in the cluster. It is never written anywhere else and never
# goes through Terraform or its state. If the cluster is rebuilt, run this again and replace
# the deploy key.
#
# Needs kubectl with access to the cluster (through the tailnet) and ssh-keygen.
set -euo pipefail

repository="seschiessl/argocd-proto"
namespace="argocd"

directory="$(mktemp -d)"
trap 'rm -rf -- "$directory"' EXIT

ssh-keygen -t ed25519 -N '' -q -C "argocd-proto of $(kubectl config current-context)" -f "$directory/key"

kubectl -n "$namespace" create secret generic argocd-proto-repository \
  --from-literal=type=git \
  --from-literal="url=git@github.com:${repository}.git" \
  --from-file=sshPrivateKey="$directory/key" \
  --dry-run=client -o yaml \
  | kubectl label --local -f - argocd.argoproj.io/secret-type=repository -o yaml \
  | kubectl apply -f -

echo
echo "Public key, the read-only deploy key of ${repository}:"
cat "$directory/key.pub"
