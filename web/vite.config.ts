import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  plugins: [react()],
  build: {
    rolldownOptions: {
      // Fixed names, because the order service allows exactly these files without a sign-in.
      output: { entryFileNames: 'app.js', assetFileNames: 'style.css' },
    },
  },
  // For "npm run dev": the page from here, the data from the running platform.
  server: { proxy: { '/api': 'http://127.0.0.1:8080' } },
  test: { environment: 'jsdom' },
});
