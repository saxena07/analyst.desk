#!/usr/bin/env bash
# Prints the top chunks (score, id, page, first 160 chars) for a query: what the model would see.
# Usage: scripts/top-chunks.sh "slippages in FY24" [HDFCBANK] [k]
set -euo pipefail
QUERY="${1:?usage: top-chunks.sh \"query\" [COMPANY] [k]}"
curl -sG localhost:8080/rag/search --data-urlencode "query=$QUERY" \
  --data-urlencode "company=${2:-}" --data-urlencode "k=${3:-5}" |
python3 -c "
import sys, json
for r in json.load(sys.stdin):
    t = ' '.join(r['text'].split())[:160]
    print('%.3f  %s  (p.%d)' % (r['score'], r['chunkId'], r['page']))
    print('       ' + t + chr(10))
"
