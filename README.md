<div align="center">

# Mihon Com Balões (Speech Bubble Magnifier Reader)

**Leitor de mangás, HQs e PDFs para Android com lupa inteligente nos balões de fala — baseado no [Mihon](https://github.com/mihonapp/mihon)**

*Android manga, comic, and PDF reader with an on-device speech bubble magnifier — an independent fork of [Mihon](https://github.com/mihonapp/mihon)*

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache%202.0-0877d2.svg)](./LICENSE)
[![Based on Mihon](https://img.shields.io/badge/Based%20on-Mihon-06599d.svg)](https://github.com/mihonapp/mihon)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-16a34a.svg)](#contribuicoes--contributing)

[Português](#-português) · [English](#-english) · [Contribuições / Contributing](#contribuicoes--contributing) · [Licença e Créditos](#licenca-e-creditos--license--credits)

</div>

> **Aviso / Notice:** Este repositório é um **fork independente e não oficial** baseado no projeto open source [Mihon](https://github.com/mihonapp/mihon) (commit base `2cf5477dd`), licenciado sob **Apache License 2.0**. Não possui afiliação oficial com o Mihon Open Source Project. Consulte o arquivo [NOTICE](./NOTICE) para o resumo completo das modificações e créditos de terceiros.

---

## 🇧🇷 Português

### Por que este projeto existe?

Ler mangás e HQs ocidentais em **telas pequenas** (smartphones) — ou páginas densas com texto miúdo mesmo em **telas grandes** (tablets) — geralmente obriga o leitor a dar zoom e arrastar a página inteira o tempo todo, perdendo o enquadramento dos quadros e o ritmo da leitura.

Este fork resolve isso criando uma **lupa localizada diretamente sobre cada balão de texto**: o balão é detectado automaticamente no próprio aparelho e ampliado em alta resolução **exatamente no local onde ele está na página**, sem mexer no zoom da página inteira e sem escurecer nem tampar a arte em volta.

### Funcionalidades para leitura confortável em telas pequenas (e grandes)

- **Lupa localizada em alta resolução (sem zoom na página):** recorta e amplia o balão diretamente da imagem original (via `BitmapRegionDecoder`), mantendo o texto nítido e a página inteira intacta ao fundo, sem escurecimento e sem moldura.
- **Recorte no formato do balão:** opção para recortar automaticamente o contorno real do balão, deixando a arte ao redor transparente para que o balão ampliado pareça pertencer naturalmente à página.
- **Zoom ajustável:** controle deslizante de **1,5x até 4,0x** nas configurações do leitor, com ajuste automático nas bordas da tela para que o balão ampliado nunca fique cortado.
- **Detecção offline no aparelho:** usa o modelo quantizado [`drmzero/ascon-bubble`](https://huggingface.co/drmzero/ascon-bubble) (`ascon-bubble-tiny-int8.onnx`) via ONNX Runtime — funciona 100% offline.
- **Modo Mangá e Modo HQ (Comic):** escolha explícita entre **Mangá** (começa pelo balão superior direito, direita → esquerda) e **HQ / Comic** (começa pelo balão superior esquerdo, esquerda → direita), com reordenação instantânea das páginas abertas.
- **Toque direto no balão:** toque diretamente sobre qualquer balão da página para abrir a lupa nele na hora, mesmo sem exibir o overlay de números.
- **Menu de navegação semi-transparente (ativável/desativável):** barra ergonômica na parte inferior com **setas grandes nas extremidades esquerda e direita** (para navegar confortavelmente com os polegares) e controles centralizados:
  - indicador clicável **`3/12`** com **seletor rápido por número** para pular para qualquer balão da página;
  - botão para **ocultar/reexibir a lupa**;
  - botão **`#`** para ligar/desligar o overlay com os números dos balões (sem entrar em edição);
  - botão de **edição manual**.
- **Overlay de números independente da edição:** visualize as caixas numeradas sobre a página e toque em qualquer balão/número para pular direto para ele sem alterar a ordem acidentalmente.
- **Editor manual de balões e ordem (com salvamento local):** corrija facilmente qualquer falha de ordem ou detecção:
  - **Ordem:** toque nos balões na sequência desejada (`1, 2, 3...`);
  - **Adicionar (`+`):** arraste sobre a página para desenhar um balão que o detector não pegou;
  - **Remover:** toque em qualquer caixa falsa/duplicada para removê-la;
  - inclui **Desfazer**, **Restaurar automático** e persistência automática por capítulo e página.
- **Gestos naturais e zoom livre:**
  - **3 toques rápidos** ocultam ou reexibem a lupa — mantendo o estado desativado mesmo ao mudar de página até você reativar;
  - **Pinça** e **toque duplo** continuam totalmente livres para dar zoom normal na página quando quiser apreciar a arte;
  - Ao avançar de página, a lupa prepara automaticamente o **1º balão**; ao retroceder, o **último balão**.
- **Suporte nativo a mangás/HQs locais em PDF:** coloque arquivos `.pdf` na fonte local do Mihon — o app gera a capa automaticamente da 1ª página e renderiza cada página sob demanda em alta nitidez usando o `PdfRenderer` nativo do Android (com cache temporário por capítulo), totalmente compatível com a lupa e o editor de balões.

### Como ativar no app

1. Abra qualquer mangá, HQ ou PDF no leitor em modo **Paginado**.
2. Toque no centro da tela → ícone de **Configurações** → aba **General**.
3. Ative **Read by speech bubble** e configure ao seu gosto:
   - **Speech bubble reading mode:** `Manga (top-right first)` ou `Comic / HQ (top-left first)`
   - **Speech bubble zoom:** `1.5x` a `4.0x`
   - **Show only the speech bubble, not the page around it**
   - **Speech bubble navigation menu** (menu semi-transparente)
   - **Show speech bubble numbers** (overlay de caixas numeradas)
   - **Tap speech bubble to zoom** (tocar direto no balão sem números)

### Branches do repositório

- **`dev`**: branch de desenvolvimento com as novidades mais recentes.
- **`stable`**: checkpoints testados e estáveis (ex.: tag `v1.0-stable`).

---

## 🇺🇸 English

### Why this project?

Reading manga and western comics on **small screens** (smartphones) — or text-heavy pages even on **large screens** (tablets) — usually forces constant page zooming and panning, breaking panel composition and reading flow.

This fork adds an **on-device localized speech bubble magnifier**: speech bubbles are detected locally and enlarged at full source resolution **right in place over the original bubble**, leaving the rest of the page unzoomed, undimmed, and unobscured.

### Key features for comfortable reading on small (and large) screens

- **Localized high-resolution bubble magnifier:** decodes only the bubble region at full resolution via `BitmapRegionDecoder` and draws it in place without changing page zoom, dimming the background, or adding frames.
- **Bubble-shape clipping:** optionally masks the magnified bubble to its actual contour so surrounding artwork remains visible.
- **Adjustable zoom level:** slider from **1.5x to 4.0x**, automatically clamped inside screen bounds so edge bubbles are never cut off.
- **Offline on-device detection:** runs [`drmzero/ascon-bubble`](https://huggingface.co/drmzero/ascon-bubble) (`ascon-bubble-tiny-int8.onnx`) locally via ONNX Runtime.
- **Manga mode & Comic/HQ mode:** explicit reading order toggle between **Manga (top-right first, R → L)** and **Comic / HQ (top-left first, L → R)** with instant re-sorting on open pages.
- **Direct tap-on-bubble zoom:** tap any speech bubble directly on the page to magnify it — even with number overlays turned off.
- **Toggleable semi-transparent navigation bar:** thumb-friendly bottom bar with **large left/right arrows at the edges** and centered tools:
  - clickable **`3/12`** indicator with a **quick number picker** to jump to any bubble on the page;
  - **hide/show magnifier** toggle;
  - **`#`** toggle to display numbered boxes without entering edit mode;
  - **manual editor** button.
- **Read-only numbered overlay:** view detected bubble numbers on the page and tap any box/number to jump straight to it without risking accidental order edits.
- **Manual bubble & order editor (persisted per page):** fix detection or ordering mistakes anytime with **Order** (tap in sequence), **Add** (drag a rectangle), **Remove** (tap to delete), **Undo**, and **Auto reset**, saved locally per chapter and page.
- **Unrestricted gestures:** **3 quick taps** pause/resume the magnifier across page turns; **pinch-to-zoom** and **double-tap zoom** stay completely free; moving to the next/previous page automatically targets the first/last bubble.
- **Native local PDF support:** place `.pdf` files in Mihon's local source folder for automatic cover generation and on-demand high-resolution rendering via Android's built-in `PdfRenderer`, fully compatible with bubble detection and magnification.

### Building from source

Requires JDK 21 and the Android SDK:

```bash
./gradlew assembleDebug
```

The generated debug APKs will be located in `app/build/outputs/apk/debug/`.

---

<a id="contribuicoes--contributing"></a>
## 🤝 Contribuições / Contributing

**Este projeto está aberto a contribuições!** Ideias, relatos de bugs, melhorias na detecção/ordenação de balões, suporte a modo Webtoon, traduções e otimizações de desempenho são muito bem-vindos.

**Contributions are welcome!** Feel free to open an **Issue** to report bugs or suggest features, or submit a **Pull Request** with improvements:

1. Faça um **Fork** deste repositório / **Fork** this repository.
2. Crie uma branch a partir de `dev` (`git checkout -b minha-melhoria`) / Create a feature branch from `dev`.
3. Faça suas alterações e teste no aparelho / Make your changes and test on a device.
4. Abra um **Pull Request** descrevendo claramente o que mudou / Open a **Pull Request** describing your changes.

*(Todas as contribuições passam por revisão do mantenedor antes de serem integradas ao repositório / All pull requests are reviewed before being merged.)*

Consulte também [CONTRIBUTING.md](./CONTRIBUTING.md) e [CODE_OF_CONDUCT.md](./CODE_OF_CONDUCT.md).

---

<a id="licenca-e-creditos--license--credits"></a>
## 📜 Licença e Créditos / License & Credits

### Créditos / Credits

- **[Mihon](https://github.com/mihonapp/mihon)** e todos os seus [contribuidores](https://github.com/mihonapp/mihon/graphs/contributors) — base open source deste leitor (Apache License 2.0).
- **[drmzero/ascon-bubble](https://huggingface.co/drmzero/ascon-bubble)** — modelo YOLOX-tiny ONNX usado na detecção de balões (Apache License 2.0).
- **[ONNX Runtime](https://github.com/microsoft/onnxruntime)** — runtime de inferência no dispositivo (MIT License).

### Aviso legal / Disclaimer

O(s) desenvolvedor(es) desta aplicação não possuem afiliação com provedores de conteúdo e esta aplicação não hospeda nenhum conteúdo.

### Licença / License

```text
Copyright © 2015 Javier Tomás
Copyright © 2024 Mihon Open Source Project
Copyright © 2026 Wiliam (wiliam3dx2y) — modifications in this fork (see NOTICE)

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```
