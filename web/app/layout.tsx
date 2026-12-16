import type { Metadata } from "next";
import "./globals.css";

export const metadata: Metadata = {
  title: "clipAclip — Creator Studio",
  description: "Turn gaming recordings into shareable highlight clips.",
};

export default function RootLayout({
  children,
}: Readonly<{
  children: React.ReactNode;
}>) {
  return (
    <html lang="en">
      <body>{children}</body>
    </html>
  );
}
