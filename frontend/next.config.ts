import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  output: "standalone",
  poweredByHeader: false,
  serverExternalPackages: ["pdfjs-dist", "@napi-rs/canvas"],
  typescript: {
    tsconfigPath: "tsconfig.build.json",
  },
};

export default nextConfig;