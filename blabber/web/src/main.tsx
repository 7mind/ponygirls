import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { App, browserEnvironment } from "./App.tsx";
import "./blabber.css";

createRoot(document.getElementById("root")!).render(<StrictMode><App environment={browserEnvironment()} /></StrictMode>);
