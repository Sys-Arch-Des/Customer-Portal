import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// In development the SPA talks to the local gateway through the Vite proxy, so the browser
// still sees a single origin. In production nginx serves the build and calls the gateway URL.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://localhost:8080',
      '/ws': { target: 'ws://localhost:8080', ws: true },
    },
  },
});
