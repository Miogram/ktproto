import { readFileSync } from "node:fs";
import { defineConfig } from "vitepress";

const version = readFileSync(new URL("../../gradle.properties", import.meta.url), "utf8")
  .match(/^version=(.+)$/m)![1]
  .trim();
const layer = readFileSync(new URL("../../schema/api.tl", import.meta.url), "utf8")
  .match(/LAYER (\d+)/)?.[1];

export default defineConfig({
  title: "ktproto",
  description: "a pure kotlin mtproto 2.0 library for telegram clients on android and the jvm",
  lang: "en",
  cleanUrls: true,
  lastUpdated: false,
  srcExclude: ["dokka/**", "README.md"],
  ignoreDeadLinks: [/^\/api\//],
  head: [
    ["link", { rel: "preload", href: "/fonts/GoogleSansFlex.woff2", as: "font", type: "font/woff2", crossorigin: "" }],
    ["meta", { name: "theme-color", content: "#475d92", media: "(prefers-color-scheme: light)" }],
    ["meta", { name: "theme-color", content: "#121319", media: "(prefers-color-scheme: dark)" }],
  ],
  markdown: {
    theme: { light: "github-light", dark: "github-dark" },
    config(md) {
      md.core.ruler.before("normalize", "ktproto-version", (state) => {
        state.src = state.src.replaceAll("@VERSION@", version).replaceAll("@LAYER@", layer ?? "");
      });
    },
  },
  themeConfig: {
    siteTitle: "ktproto",
    nav: [
      { text: "guide", link: "/guide/getting-started", activeMatch: "^/guide/" },
      { text: "api reference", link: "/api/index.html", target: "_self" },
      {
        text: `v${version}`,
        items: [
          { text: "installation", link: "/guide/installation" },
          { text: "publishing and releases", link: "/guide/publishing" },
          { text: `tl layer ${layer ?? ""}`.trim(), link: "/guide/layer-upgrades" },
        ],
      },
    ],
    sidebar: {
      "/guide/": [
        {
          text: "start",
          items: [
            { text: "getting started", link: "/guide/getting-started" },
            { text: "installation", link: "/guide/installation" },
            { text: "architecture", link: "/guide/architecture" },
          ],
        },
        {
          text: "using the client",
          items: [
            { text: "sessions and data centers", link: "/guide/sessions-and-dcs" },
            { text: "file uploads and downloads", link: "/guide/files" },
            { text: "secret chats", link: "/guide/secret-chats" },
            { text: "android", link: "/guide/android" },
          ],
        },
        {
          text: "shipping",
          items: [
            { text: "testing with the fake server", link: "/guide/testing" },
            { text: "r8 and proguard", link: "/guide/r8" },
            { text: "layer upgrades", link: "/guide/layer-upgrades" },
            { text: "publishing and releases", link: "/guide/publishing" },
            { text: "faq", link: "/guide/faq" },
          ],
        },
        {
          text: "reference",
          items: [{ text: "api reference", link: "/api/index.html", target: "_self" }],
        },
      ],
    },
    outline: { level: [2, 3], label: "on this page" },
    search: {
      provider: "local",
      options: {
        translations: {
          button: { buttonText: "search", buttonAriaLabel: "search" },
          modal: {
            displayDetails: "show details",
            resetButtonTitle: "clear",
            backButtonTitle: "close",
            noResultsText: "no results for",
            footer: { selectText: "open", navigateText: "move", closeText: "close" },
          },
        },
      },
    },
    docFooter: { prev: "previous", next: "next" },
    darkModeSwitchLabel: "appearance",
    sidebarMenuLabel: "menu",
    returnToTopLabel: "back to top",
    footer: {
      message: "released under the gnu general public license v3.0 only",
      copyright: `ktproto ${version}`,
    },
  },
});
