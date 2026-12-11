(function () {
  "use strict";

  var STYLES = {
    ledger: {
      code: "01",
      name: "Libro mayor",
      thesis: "Autoridad editorial: papel cálido, serif de titular, cifras tabulares y hairlines. Fin se lee como un estado de cuenta impreso, no como un dashboard genérico.",
      palette: [
        { hex: "#F4EFE5", name: "Papel" },
        { hex: "#1D1A16", name: "Tinta" },
        { hex: "#8A2F2F", name: "Oxblood" },
        { hex: "#2F6B4F", name: "Saldo" },
        { hex: "#D9CFBE", name: "Regla" }
      ],
      type: "Fraunces + Inter",
      radius: "2 px",
      motion: "Subrayado y elevación de 2 px",
      density: "Media",
      desktop: "Riel lateral con marca serif, tablas densas y jerarquía de periódico.",
      mobile: "Masthead compacto, tarjetas apiladas y bottom nav de 5 destinos."
    },
    signal: {
      code: "02",
      name: "Señal",
      thesis: "Sistema suizo: rejilla estricta, negro/blanco y rojo de señal, cero radios. La jerarquía hace el trabajo; nada decorativo.",
      palette: [
        { hex: "#FFFFFF", name: "Blanco" },
        { hex: "#111111", name: "Negro" },
        { hex: "#E23B2E", name: "Señal" },
        { hex: "#0A6B3D", name: "Ingreso" },
        { hex: "#E3E3E3", name: "Grilla" }
      ],
      type: "Archivo",
      radius: "0 px",
      motion: "Inversión instantánea, sin sombras",
      density: "Alta",
      desktop: "Rejilla de 12 columnas, navegación numerada y reglas negras de 2 px.",
      mobile: "Una columna, botones full-width y barra de acción roja."
    },
    marea: {
      code: "03",
      name: "Marea",
      thesis: "Fintech serena: verde profundo, superficies suaves y radios generosos. Baja la ansiedad del dinero sin perder precisión.",
      palette: [
        { hex: "#F5F8F6", name: "Espuma" },
        { hex: "#0E4F4A", name: "Marea" },
        { hex: "#CFE8DF", name: "Menta" },
        { hex: "#E98A6B", name: "Coral" },
        { hex: "#14332F", name: "Tinta" }
      ],
      type: "Manrope",
      radius: "18 px",
      motion: "Elevación suave y escala 1.01",
      density: "Baja",
      desktop: "Sidebar profundo, tarjetas aireadas y gráficos con barras redondeadas.",
      mobile: "Tarjetas apiladas, métricas en 2 columnas y bottom nav."
    },
    terminal: {
      code: "04",
      name: "Terminal",
      thesis: "Consola de operador: grafito, mono, densidad alta y acentos ámbar/verde. Para quien quiere ver todo el ledger de un vistazo.",
      palette: [
        { hex: "#0B0F14", name: "Grafito" },
        { hex: "#111820", name: "Panel" },
        { hex: "#F2B544", name: "Ámbar" },
        { hex: "#58C98B", name: "Verde" },
        { hex: "#26313D", name: "Línea" }
      ],
      type: "JetBrains Mono + Inter",
      radius: "6 px",
      motion: "Highlight de fila, sin animaciones de scroll",
      density: "Alta",
      desktop: "Riel de iconos de 64 px, tablas compactas y topbar de comando.",
      mobile: "Feed apilado, montos mono y bottom nav de 5 iconos."
    },
    atelier: {
      code: "05",
      name: "Atelier",
      thesis: "Minimalismo cálido: papel hueso, serif editorial y arcilla. Un cuaderno de cuentas de estudio, con márgenes amplios y una sola idea por bloque.",
      palette: [
        { hex: "#F5F1EA", name: "Hueso" },
        { hex: "#2B211B", name: "Espresso" },
        { hex: "#C46A4A", name: "Arcilla" },
        { hex: "#7A8064", name: "Oliva" },
        { hex: "#D8CBBD", name: "Arena" }
      ],
      type: "Cormorant Garamond + Inter",
      radius: "10 px",
      motion: "Subrayados lentos y zoom 1.02",
      density: "Media-baja",
      desktop: "Navegación superior, contenido centrado a 1120 px y grilla editorial.",
      mobile: "Masthead mínimo, una columna y bottom nav."
    }
  };

  var ORDER = ["ledger", "signal", "marea", "terminal", "atelier"];
  var app = document.getElementById("app");
  var device = document.getElementById("device");
  var compare = document.getElementById("compare");
  var gallery = document.querySelector(".gallery");
  var compareGrid = document.getElementById("compare-grid");
  var panel = document.getElementById("style-panel");
  var state = { style: "ledger", device: "web", screen: "dashboard", compare: false };

  function meta() {
    return STYLES[state.style];
  }

  function setPressed(selector, attribute, value) {
    document.querySelectorAll(selector).forEach(function (button) {
      button.setAttribute(attribute, button.dataset[value] === state[value] ? "true" : "false");
    });
  }

  function updatePanel() {
    var item = meta();
    document.getElementById("style-index").textContent = "Dirección " + item.code + " / 05";
    document.getElementById("style-name").textContent = item.name;
    document.getElementById("style-thesis").textContent = item.thesis;
    document.getElementById("style-type").textContent = item.type;
    document.getElementById("style-radius").textContent = item.radius;
    document.getElementById("style-motion").textContent = item.motion;
    document.getElementById("style-density").textContent = item.density;
    document.getElementById("style-desktop").textContent = item.desktop;
    document.getElementById("style-mobile").textContent = item.mobile;
    document.getElementById("stage-name").textContent = item.code + " · " + item.name;
    panel.style.borderTop = "3px solid " + item.palette[2].hex;

    var swatches = document.getElementById("style-swatches");
    swatches.innerHTML = "";
    item.palette.forEach(function (color) {
      var wrap = document.createElement("div");
      wrap.className = "swatch-item";
      var chip = document.createElement("div");
      chip.className = "swatch";
      chip.style.background = color.hex;
      chip.title = color.name + " " + color.hex;
      chip.setAttribute("aria-label", color.name + " " + color.hex);
      var label = document.createElement("span");
      label.className = "swatch-hex";
      label.textContent = color.hex;
      wrap.appendChild(chip);
      wrap.appendChild(label);
      swatches.appendChild(wrap);
    });
  }

  function updateScreenChrome() {
    var paths = { dashboard: "dashboard", reports: "reports", ask: "ask" };
    var url = document.querySelector(".chrome-browser .url");
    if (url) {
      url.textContent = "fin.example.com/" + paths[state.screen];
    }
    var labels = { dashboard: "Dashboard", reports: "Reports", ask: "Ask" };
    var crumb = document.querySelector(".app-topbar .crumb strong");
    if (crumb) {
      crumb.textContent = labels[state.screen];
    }
    document.querySelectorAll(".app-sidebar .nav-item").forEach(function (item) {
      var label = item.querySelector(".nav-label");
      item.classList.toggle("active", label && label.textContent === labels[state.screen]);
    });
    var bottom = document.querySelectorAll(".app-bottomnav a");
    var bottomIndex = { dashboard: 0, reports: 3, ask: 4 };
    bottom.forEach(function (link, index) {
      link.classList.toggle("active", index === bottomIndex[state.screen]);
    });
  }

  function setStyle(style) {
    if (!STYLES[style]) {
      return;
    }
    state.style = style;
    app.dataset.style = style;
    document.querySelectorAll(".style-tab").forEach(function (tab) {
      tab.setAttribute("aria-selected", tab.dataset.style === style ? "true" : "false");
    });
    history.replaceState(null, "", "#" + style);
    updatePanel();
  }

  function setDevice(next) {
    state.device = next;
    device.dataset.device = next;
    setPressed(".g-controls [data-device]", "aria-pressed", "device");
  }

  function setScreen(next) {
    state.screen = next;
    app.dataset.screen = next;
    document.querySelectorAll(".screen").forEach(function (screen) {
      screen.classList.toggle("is-active", screen.dataset.screen === next);
    });
    setPressed(".g-controls [data-screen]", "aria-pressed", "screen");
    updateScreenChrome();
  }

  function buildCompare() {
    compareGrid.innerHTML = "";
    ORDER.forEach(function (key) {
      var item = STYLES[key];
      var card = document.createElement("button");
      card.type = "button";
      card.className = "compare-card";
      card.setAttribute("aria-label", "Ver el estilo " + item.name);

      var frame = document.createElement("div");
      frame.className = "mini-frame";
      var canvas = document.createElement("div");
      canvas.className = "mini-canvas";
      var clone = app.cloneNode(true);
      clone.removeAttribute("id");
      clone.querySelectorAll("[id]").forEach(function (node) { node.removeAttribute("id"); });
      clone.dataset.style = key;
      clone.dataset.screen = "dashboard";
      clone.querySelectorAll(".screen").forEach(function (screen) {
        screen.classList.toggle("is-active", screen.dataset.screen === "dashboard");
      });
      clone.querySelectorAll("a, button, input, select").forEach(function (node) { node.tabIndex = -1; });
      clone.setAttribute("aria-hidden", "true");
      canvas.appendChild(clone);
      frame.appendChild(canvas);
      card.appendChild(frame);

      var title = document.createElement("h3");
      title.textContent = item.code + " · " + item.name;
      card.appendChild(title);
      var copy = document.createElement("p");
      copy.textContent = item.thesis;
      card.appendChild(copy);
      var tag = document.createElement("span");
      tag.className = "tag";
      tag.textContent = item.type + " · " + item.radius;
      card.appendChild(tag);

      card.addEventListener("click", function () {
        setStyle(key);
        setCompare(false);
        window.scrollTo({ top: 0, behavior: "auto" });
      });
      compareGrid.appendChild(card);
    });
  }

  function setCompare(open) {
    state.compare = open;
    compare.hidden = !open;
    gallery.hidden = open;
    document.getElementById("compare-toggle").setAttribute("aria-expanded", open ? "true" : "false");
    if (open) {
      buildCompare();
      compare.scrollIntoView({ block: "start" });
    }
  }

  document.querySelectorAll(".style-tab").forEach(function (tab) {
    tab.addEventListener("click", function () { setStyle(tab.dataset.style); });
  });
  document.querySelectorAll(".g-controls [data-device]").forEach(function (button) {
    button.addEventListener("click", function () { setDevice(button.dataset.device); });
  });
  document.querySelectorAll(".g-controls [data-screen]").forEach(function (button) {
    button.addEventListener("click", function () { setScreen(button.dataset.screen); });
  });
  document.getElementById("compare-toggle").addEventListener("click", function () {
    setCompare(!state.compare);
  });
  document.getElementById("compare-close").addEventListener("click", function () {
    setCompare(false);
  });

  document.querySelector(".style-tabs").addEventListener("keydown", function (event) {
    if (event.key !== "ArrowRight" && event.key !== "ArrowLeft") {
      return;
    }
    var tabs = Array.prototype.slice.call(document.querySelectorAll(".style-tab"));
    var index = tabs.indexOf(document.activeElement);
    if (index === -1) {
      return;
    }
    event.preventDefault();
    var next = tabs[(index + (event.key === "ArrowRight" ? 1 : -1) + tabs.length) % tabs.length];
    next.focus();
    next.click();
  });

  var initial = window.location.hash.replace("#", "");
  if (STYLES[initial]) {
    state.style = initial;
  }
  setStyle(state.style);
  setDevice("web");
  setScreen("dashboard");
  setCompare(false);
})();
