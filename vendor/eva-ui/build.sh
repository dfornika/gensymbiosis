#!/bin/sh
# Rebuild dist/eva-ui.js and the page's eva-ui.css from src/. Run from the
# repository root: sh vendor/eva-ui/build.sh
set -e
banner='/*! Parts of Evangelion UI, MIT: see vendor/eva-ui/LICENSE */'
common="vendor/eva-ui/src/index.ts --bundle --format=cjs --legal-comments=none --target=es2017
  --external:react --external:react-dom --external:react/jsx-runtime --jsx=automatic --loader:.css=css"
# The JS keeps its line breaks: the browser-test build's Closure pass can't
# read it squeezed onto one line. The release build minifies it anyway.
npx --yes esbuild@0.25.12 $common --minify-syntax --minify-identifiers \
  --banner:js="$banner" --outfile=vendor/eva-ui/dist/eva-ui.js
rm vendor/eva-ui/dist/eva-ui.css
npx --yes esbuild@0.25.12 $common --minify --banner:css="$banner" --outfile=/tmp/eva-ui-build/eva-ui.js
mkdir -p resources/public/ui/eva
mv /tmp/eva-ui-build/eva-ui.css resources/public/ui/eva/eva-ui.css
rm -r /tmp/eva-ui-build
