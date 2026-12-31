#!/usr/bin/env bash
# Fails if a tracked file is an .env file or contains something that looks like a key.
set -euo pipefail
cd "$(dirname "$0")/../.."
if git ls-files | grep -E '(^|/)\.env($|\.)' | grep -v '\.env\.example$'; then
  echo "An .env file is tracked"; exit 1
fi
if git grep -nIE 'qf_[a-f0-9]{12}\.[A-Za-z0-9_-]{32,}|-----BEGIN [A-Z ]*PRIVATE KEY|(ghp|gho|ghs)_[A-Za-z0-9]{36}|AKIA[0-9A-Z]{16}|^(POSTGRES_PASSWORD|SIGNING_SECRET|INTERNAL_TOKEN|TURN_SECRET)=[0-9a-f]{32}' -- .; then
  echo "Something that looks like a secret is tracked"; exit 1
fi
echo "No secrets found"
