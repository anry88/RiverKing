# Web production build

The browser and the Mini App load checked-in, content-hashed JavaScript and CSS
on the game origin. The official Telegram Web App SDK remains external and
deferred. Optional analytics are loaded by the client without blocking startup.

After editing the original web scripts or the HTML template, regenerate from
`src/main/web-build`:

```sh
npm ci --ignore-scripts --no-audit --no-fund
npm run build
npm run check
```

Commit the changed index, versioned outputs, their gzip/Brotli copies and the
checksum manifest together. Gradle validates the packaging inputs and outputs
without Node or npm. CI recompiles the sources and verifies both compression
variants. Ktor negotiates compressed static files only under `/app/bundles`;
images and authenticated JSON endpoints are not changed.
