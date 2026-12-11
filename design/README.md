# Fin — 5 direcciones de diseño

Cinco sistemas visuales completos para la misma aplicación: el mismo dashboard,
los mismos reportes, el mismo Ask y los mismos datos reales del seed. Cada uno
está pensado para verse igual de terminado en web, desktop y móvil.

> **Elegido: Señal (02).** La app web ya usa estos tokens; desktop y Android
> reutilizarán `design/senal/tokens.json` cuando se construyan.

## Abrir la galería

Abrí `design/index.html` en un navegador (no necesita servidor ni build).

- **Estilos:** las pestañas 01-05 cambian el sistema completo.
- **Dispositivo:** Web, Desktop y Móvil cambian el marco y el layout responsivo.
- **Pantalla:** Dashboard, Reportes y Ask muestran tres superficies reales.
- **Comparar los 5:** una fila con los cinco dashboards para decidir de un vistazo.

Los screenshots de referencia están en `design/screens/`.

## Las cinco direcciones

| # | Nombre | Tesis | Tipografía | Radio | Mejor para | Riesgo |
|---|---|---|---|---|---|---|
| 01 | **Libro mayor** | Estado de cuenta impreso: papel cálido, serif, hairlines. | Fraunces + Inter | 2 px | Confianza, marca propia, producto premium. | Puede leerse más editorial que app. |
| 02 | **Señal** | Sistema suizo: rejilla, negro/blanco, rojo de señal, cero radios. | Archivo | 0 px | Un producto con personalidad fuerte y memoria visual. | Alto contraste y mayúsculas pueden cansar a diario. |
| 03 | **Marea** | Fintech serena: verde profundo, superficies suaves, radios generosos. | Manrope | 18 px | Público mainstream y uso diario sin fricción. | Menos diferencial frente a otras fintech. |
| 04 | **Terminal** | Consola de operador: grafito, mono, densidad y acentos ámbar/verde. | JetBrains Mono + Inter | 6 px | Power users, CLI/MCP, ledger denso. | Puede intimidar a un usuario no técnico. |
| 05 | **Atelier** | Minimalismo cálido: papel hueso, serif editorial, arcilla. | Cormorant Garamond + Inter | 10 px | Producto de autor, calma y márgenes amplios. | Menos densidad para tablas grandes. |

## Cómo elegir

- Si querés que Fin se vea **distinto a una fintech genérica**, empezá por **Libro mayor**.
- Si querés **masividad y calma**, **Marea** es la apuesta más segura.
- Si el producto se vende como **herramienta para power users**, **Terminal** es el más coherente con el CLI/MCP.
- **Señal** es la opción más memorable y también la más agresiva.
- **Atelier** es la más editorial y premium; pide menos densidad y más aire.

La recomendación original era **Libro mayor** como dirección principal, con la
claridad de **Marea** en las pantallas de uso diario. El usuario eligió **Señal**:
es la opción más memorable y la que mejor conecta con un producto que se usa a
diario para leer números, no para decorarlos. Los tokens están en
`design/senal/tokens.json` y la implementación web en `apps/fin-web`.

## Lo que comparten las cinco

- Un solo sistema por dirección: un botón, una tarjeta, una escala de radio y una tipografía.
- Datos reales del seed: €14.865,06 netos, 36 transacciones, diciembre 2026. Ningún número inventado.
- Sin violeta, sin gradientes decorativos, sin métricas de stock.
- 44 px mínimos de área táctil en móvil, foco visible, `prefers-reduced-motion`.
- Layouts probados a 1440, 1180, 390 y en los tres modos de dispositivo.

## Adaptación de tasteskill 2.5

La skill está pensada para sitios de empresa. Acá se tomaron sus reglas que
aplican a una app: un sistema, contenido real, jerarquía tipográfica, movimiento
sobrio, accesibilidad, responsive y nada de efectos porque sí. El gate de landing
no se ejecutó porque estas son pantallas de producto, no una landing page.

## Archivos

- `index.html` — estructura de la galería y las tres pantallas de la app.
- `gallery.css` — shell neutral, marcos de dispositivo y layout de la app.
- `themes.css` — los cinco sistemas (variables + overrides de layout).
- `gallery.js` — cambio de estilo, dispositivo, pantalla y comparación.
- `screens/` — capturas de referencia (web, desktop, móvil, reportes y ask).

## Próximo paso

Elegí una dirección. Con la elegida se implementa el sistema de tokens en
`apps/fin-web`, se replica en la app desktop y en Android, y se reemplazan los
estilos actuales sin tocar la lógica ni los datos.
