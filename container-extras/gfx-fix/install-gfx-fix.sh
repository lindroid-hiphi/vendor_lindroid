#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE}")" && pwd)"

ldb "cat > /usr/local/bin/gl4es && chmod 755 /usr/local/bin/gl4es" < "$DIR/gl4es"
ldb "mkdir -p /usr/local/share/applications && cat > /usr/local/share/applications/supertuxkart.desktop" < "$DIR/supertuxkart.desktop"
ldb "chmod 0666 /dev/dma_heap/system /dev/dma_heap/qcom,system 2>/dev/null || true"
ldb "su - lindroid -c 'XDG_RUNTIME_DIR=/run/user/1000 kbuildsycoca6 2>/dev/null || update-desktop-database /usr/local/share/applications 2>/dev/null || true'"
