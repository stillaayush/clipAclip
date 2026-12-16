import type { Config } from "tailwindcss";

const config: Config = {
  content: ["./app/**/*.{js,ts,jsx,tsx,mdx}"],
  theme: {
    extend: {
      colors: {
        ink: "#0b0d12",
        panel: "#11141c",
        line: "#282d39",
        accent: "#9af25c",
      },
    },
  },
  plugins: [],
};

export default config;
