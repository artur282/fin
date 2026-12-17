# Señal tokens

Sistema elegido para Fin: blanco, tinta negra y un solo rojo de señal. Sin
radios, sin sombras, bordes de 2 px y etiquetas en mayúsculas con tracking.

- `tokens.json` es la fuente para desktop (Tauri) y Android (Compose).
- La app web los aplica en `apps/fin-web/src/index.css` (tema de Tailwind v4) y
  en los primitives de `src/components/ui.tsx`.
- La galería completa vive en `design/index.html`; los screenshots de referencia
  en `design/screens/`.

## Reglas

1. Un solo acento: el rojo `#E23B2E` para marcas, gráficos y focos. Texto,
   enlaces y controles llenos usan `signalDark #C7261B` (5.64:1 sobre blanco) y
   `signalOnDark #FF8A7A` sobre negro.
2. Verde solo para positivo/on-track; ámbar solo para warning; rojo para señal y
   negativo. Texto de advertencia sobre tintes ámbar usa `warningInk #7A4A00`.
3. Bordes de 2 px en superficies interactivas; 0 de radio; 0 de sombra.
4. Archivo para todo; JetBrains Mono solo para identificadores y código.
5. Etiquetas y botones en mayúsculas; títulos de página en mayúsculas y 900.
6. Sidebar negro en desktop; bottom nav + drawer negro en móvil.
