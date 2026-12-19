import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

// Debug builds take probe, everything else the no-op twin: PROBE=true picks probe, like -Panatero.probe=true.
const probe = process.env.PROBE === "true";

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: probe ? {} : { "@anatero/probe-web": "@anatero/probe-web/noop" },
    // The library is linked from ../ with React of its own for its tests: use one React.
    dedupe: ["react", "react-dom"],
  },
});
