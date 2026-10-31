import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5174,
    strictPort: true,
    proxy: { '/api/v1': 'http://localhost:8080' },
  },
  test: { environment: 'jsdom', setupFiles: ['./src/test-setup.ts'] },
});
