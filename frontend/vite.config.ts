/// <reference types="vitest" />
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      // Dev server forwards API and SSE traffic to the Spring Boot backend,
      // so the app always talks to same-origin relative URLs. Override with
      // BACKEND_PROXY when 8080 is taken by another service.
      '/api': {
        target: process.env.BACKEND_PROXY ?? 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['src/test/setup.ts'],
    globals: true,
  },
});
