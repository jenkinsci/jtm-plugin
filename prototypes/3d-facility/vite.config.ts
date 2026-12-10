import { defineConfig } from 'vite';

/**
 * Triage through JTM (`?jtm=/jenkins/jtm`): the browser talks to this server
 * only, which forwards /jenkins/… to Jenkins – no CORS setup needed.
 *   JTM_JENKINS  Jenkins URL incl. context path (default http://localhost:8080/jenkins
 *                = `hpi:run`; a Jenkins at the root: http://host:8080)
 *   JTM_AUTH     optional "user:apiToken" (Jenkins then needs no login and no crumb)
 */
const jenkinsUrl = new URL(process.env.JTM_JENKINS ?? 'http://localhost:8080/jenkins');
const contextPath = jenkinsUrl.pathname.replace(/\/+$/, '');
const jenkins = {
  '/jenkins': {
    target: jenkinsUrl.origin,
    changeOrigin: true,
    rewrite: (path: string) => path.replace(/^\/jenkins/, contextPath),
    ...(process.env.JTM_AUTH ? { auth: process.env.JTM_AUTH } : {}),
  },
};

/**
 * `vite build --mode plugin` (npm run build:plugin, run by the plugin's Maven
 * build): output for the JTM plugin, which serves it at /jtm/3d/ – no sample
 * data, no source maps, into JTM3D_OUT_DIR.
 */
export default defineConfig(({ mode }) => {
  const plugin = mode === 'plugin';
  return {
    base: './',
    server: { port: 5173, open: false, proxy: jenkins },
    preview: { proxy: jenkins },
    // three.js alone is ~550 kB minified (~140 kB gzip); that is expected.
    build: {
      target: 'es2022',
      sourcemap: !plugin,
      chunkSizeWarningLimit: 800,
      copyPublicDir: !plugin,
      ...(plugin ? { outDir: process.env.JTM3D_OUT_DIR ?? 'dist-plugin', emptyOutDir: true } : {}),
    },
  };
});
