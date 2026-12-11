#!/usr/bin/env bash
set -euo pipefail

CERT_NAME="${1:-LingoMac Local Signing}"

if security find-identity -v -p codesigning 2>/dev/null | grep -q "\"$CERT_NAME\""; then
  echo "✓ Code signing certificate \"$CERT_NAME\" already exists in your keychain."
  security find-identity -v -p codesigning | grep "\"$CERT_NAME\""
  exit 0
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

cat > "$TMP_DIR/cert.cnf" <<EOF
[ req ]
distinguished_name = req_distinguished_name
x509_extensions = v3_codesign
prompt = no

[ req_distinguished_name ]
CN = $CERT_NAME

[ v3_codesign ]
keyUsage = critical, digitalSignature
extendedKeyUsage = critical, codeSigning
basicConstraints = critical, CA:false
subjectKeyIdentifier = hash
EOF

echo "==> Generating 10-year local self-signed Code Signing certificate: $CERT_NAME..."
openssl req -x509 -newkey rsa:2048 -nodes \
  -keyout "$TMP_DIR/key.pem" \
  -out "$TMP_DIR/cert.pem" \
  -days 3650 \
  -config "$TMP_DIR/cert.cnf" 2>/dev/null

PASS="lingomac-temp-$(date +%s)"
PKCS12_ARGS=(-export)
if openssl version 2>/dev/null | grep -q "^OpenSSL 3"; then
  PKCS12_ARGS+=(-legacy)
fi
openssl pkcs12 "${PKCS12_ARGS[@]}" \
  -inkey "$TMP_DIR/key.pem" \
  -in "$TMP_DIR/cert.pem" \
  -out "$TMP_DIR/cert.p12" \
  -passout "pass:$PASS"

LOGIN_KEYCHAIN="$HOME/Library/Keychains/login.keychain-db"

echo "==> Importing certificate into login keychain..."
security import "$TMP_DIR/cert.p12" \
  -k "$LOGIN_KEYCHAIN" \
  -P "$PASS" \
  -T /usr/bin/codesign

echo "==> Trusting certificate for Code Signing (macOS may prompt for your login password once)..."
security add-trusted-cert -r trustRoot -p codeSign -k "$LOGIN_KEYCHAIN" "$TMP_DIR/cert.pem"

echo "==> Verifying valid code signing identity..."
security find-identity -v -p codesigning | grep "\"$CERT_NAME\""
echo "✓ Done! Future ./scripts/build_app.sh and ./scripts/build_dmg.sh runs will automatically sign with \"$CERT_NAME\"."
