import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// The build goes into the starter's jar. Fixed file names, because the starter serves only files it knows.
export default defineConfig({
  base: './',
  plugins: [react()],
  build: {
    outDir: '../starter/src/main/resources/io/fetchwise/dashboard',
    emptyOutDir: true,
    modulePreload: false,
    license: { fileName: 'licenses.md' },
    rollupOptions: {
      output: { entryFileNames: 'app.js', assetFileNames: 'app.[ext]' },
    },
  },
  // `npm run dev` shows the report of an application running on port 8080.
  server: { proxy: { '/report.json': { target: 'http://localhost:8080', rewrite: () => '/fetchwise/report.json' } } },
});
