<div align="center">

# Mihon Com Balões

**Leitor de mangás, HQs e PDFs para Android com lupa inteligente nos balões de fala — baseado no [Mihon](https://github.com/mihonapp/mihon)**

*Android manga, comic, and PDF reader with a localized speech bubble magnifier — an independent fork of [Mihon](https://github.com/mihonapp/mihon)*

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache%202.0-0877d2.svg)](./LICENSE)
[![Based on Mihon](https://img.shields.io/badge/Based%20on-Mihon-06599d.svg)](https://github.com/mihonapp/mihon)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-16a34a.svg)](#contribuicoes--contributing)

[Português](#-português) · [English](#-english) · [Contribuições / Contributing](#contribuicoes--contributing) · [Licença e Créditos](#licenca-e-creditos--license--credits)

</div>

> **Aviso / Notice:** Fork independente e não oficial baseado no [Mihon](https://github.com/mihonapp/mihon) (Apache License 2.0). Não possui afiliação oficial com o Mihon Open Source Project. Consulte [NOTICE](./NOTICE) para os detalhes das modificações e créditos.

---

## 🇧🇷 Português

Leitor focado em tornar a leitura de mangás e HQs confortável tanto em **telas pequenas** (smartphones) quanto em **telas grandes** (tablets), ampliando cada balão de texto diretamente sobre a página — sem precisar dar zoom nem arrastar a página inteira.

### Principais funcionalidades

- **Lupa localizada nos balões:** detecta os balões offline no próprio aparelho e amplia cada balão no lugar exato onde ele está, com animações suaves, recorte no formato do balão e a página inteira intacta ao fundo.
- **Zoom ajustável (1,5x a 4,0x):** ajuste o nível de ampliação nas configurações ou em tempo real direto na barra inferior de leitura.
- **Modo Mangá e Modo HQ:** ordenação automática adaptada para mangás (direita → esquerda) e HQs ocidentais (esquerda → direita).
- **Navegação flexível:** navegue balão a balão usando o **menu inferior semitransparente**, **zonas de toque na tela** (ambos podem ser usados juntos) ou **tocando diretamente sobre qualquer balão** para abrir ou fechar o zoom. Segurar as setas do menu pula direto de página.
- **Zoom normal sempre livre:** toque duplo e gesto de pinça continuam livres para aproximar a página; 3 toques rápidos pausam ou retomam a lupa.
- **Editor manual de balões:** reordene, adicione, mova, redimensione ou remova balões diretamente na página, com salvamento automático.
- **Efeito de virar página (Page Curl):** transição opcional que simula o dobrar de uma folha real, respeitando a direção de leitura (Mangá ou HQ).
- **Fundo temático no leitor:** opção de preencher as margens em tela cheia com arte discreta temática de Mangá ou HQ.
- **Suporte a PDF e EPUB locais:** leia arquivos `.pdf`, `.epub`, `.cbz` e `.cbr` direto da fonte local com suporte completo à lupa e ao editor de balões.

### Como ativar

No leitor (modo **Paginado**), abra **Configurações → Geral** e ative **Read by speech bubble**.

---

## 🇺🇸 English

An Android reader designed for comfortable manga and comic reading on both **small screens** (phones) and **large screens** (tablets), magnifying each speech bubble right in place without zooming or panning the full page.

### Key features

- **Localized speech bubble magnifier:** detects speech bubbles offline on-device and magnifies each one directly over its original position with smooth animations, bubble-shape clipping, and an unaltered page underneath.
- **Adjustable zoom (1.5x to 4.0x):** configure magnification in settings or adjust it live from the bottom navigation bar.
- **Manga & Comic modes:** automatic reading-order detection tailored to Manga (right-to-left) and Western comics (left-to-right).
- **Flexible navigation:** step through bubbles using the **semi-transparent bottom bar**, **screen tap zones** (usable simultaneously), or by **tapping directly on any bubble** to open or close its zoom. Long-pressing the bar arrows skips directly between pages.
- **Unrestricted page zoom:** pinch-to-zoom and double-tap zoom remain free; 3 quick taps pause or resume the magnifier.
- **Manual bubble editor:** reorder, add, move, resize, or delete bubbles directly on the page with automatic local persistence.
- **Page curl effect:** optional paper-turn transition that adapts to Manga and Comic reading directions.
- **Thematic reader backgrounds:** optional subtle Manga or Comic artwork behind full-screen portrait margins.
- **Local PDF & EPUB support:** read local `.pdf`, `.epub`, `.cbz`, and `.cbr` files with full bubble magnifier and editor support.

### Building from source

Requires JDK 21 and the Android SDK:

```bash
./gradlew assembleDebug
```

---

<a id="contribuicoes--contributing"></a>
## 🤝 Contribuições / Contributing

Contribuições são bem-vindas! Abra uma **Issue** para relatar bugs ou sugerir melhorias, ou envie um **Pull Request** a partir da branch `dev` (toda alteração passa por revisão antes de ser integrada).

Contributions are welcome! Open an **Issue** or submit a **Pull Request** targeting `dev` (all PRs are reviewed before merging).

---

<a id="licenca-e-creditos--license--credits"></a>
## 📜 Licença e Créditos / License & Credits

- **[Mihon](https://github.com/mihonapp/mihon)** e contribuidores — base open source (Apache License 2.0).
- **[ogkalu/comic-text-and-bubble-detector](https://huggingface.co/ogkalu/comic-text-and-bubble-detector)** — modelo RT-DETR v4 ONNX para detecção de balões (Apache License 2.0).
- **[ONNX Runtime](https://github.com/microsoft/onnxruntime)** — runtime de inferência no dispositivo (MIT License).

```text
Copyright © 2015 Javier Tomás
Copyright © 2024 Mihon Open Source Project
Copyright © 2026 Wiliam (wiliam3dx2y) — modifications in this fork (see NOTICE)

Licensed under the Apache License, Version 2.0 (see LICENSE).
```
