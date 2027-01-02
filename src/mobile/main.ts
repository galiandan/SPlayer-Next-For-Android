import "virtual:uno.css";
import "./expressive.css";
import piniaPersistedstate from "pinia-plugin-persistedstate";
import i18n from "@/i18n";
import { installAndroidApiShim } from "./androidBridge";
import MobileApp from "./MobileApp.vue";

// 必须在任何 store 初始化前安装兼容层
installAndroidApiShim();

const pinia = createPinia();
pinia.use(piniaPersistedstate);

const app = createApp(MobileApp);
app.use(pinia);
app.use(i18n);
app.mount("#app");
