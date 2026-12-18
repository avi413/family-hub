#!/usr/bin/env bash
# One-time (and after changes) deploy of the cloud function, run from Google Cloud Shell:
#   git clone https://github.com/avi413/family-hub && bash family-hub/functions/deploy.sh
set -e
P=family-hub-9c084
cd "$(dirname "$0")"
# The function must run where the database is.
LOC=$(gcloud firestore databases describe --database='(default)' --project=$P --format='value(locationId)' 2>/dev/null || true)
case "$LOC" in
  nam5|"") R=us-central1 ;;
  eur3) R=europe-west1 ;;
  *) R=$LOC ;;
esac
echo "Database location: ${LOC:-unknown} -> function region: $R"
echo "{\"region\":\"$R\"}" > region.json
npm install --no-audit --no-fund
cd ..
npx -y firebase-tools@latest login --no-localhost
npx -y firebase-tools@latest deploy --only functions --project $P --force
echo "Done. Instant notifications are on."
