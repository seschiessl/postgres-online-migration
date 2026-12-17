import { createApp } from "vue";
import App from "./App.vue";
import "./style.css";

// shadcn themes by the class `dark`: follow the setting of the system.
const dark = window.matchMedia("(prefers-color-scheme: dark)");
const apply = () => document.documentElement.classList.toggle("dark", dark.matches);
apply();
dark.addEventListener("change", apply);

createApp(App).mount("#app");
