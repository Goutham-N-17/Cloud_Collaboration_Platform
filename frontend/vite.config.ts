import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

const backend = process.env.COLLAB_BACKEND ?? 'http://localhost:8080';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    strictPort: true,
    proxy: { '/api': backend, '/ws': { target: backend, ws: true } },
  },
  build: { sourcemap: false },
  test: { include: ['src/**/*.test.{ts,tsx}'], restoreMocks: true },
});
