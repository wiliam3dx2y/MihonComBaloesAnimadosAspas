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

- **Lupa localizada animada em alta resolução (sem zoom na página):** recorta e amplia o balão diretamente da imagem original (via `BitmapRegionDecoder`), com **animação suave de zoom-in / zoom-out / transição entre balões**, **sombra 3D suave**, pré-renderização LRU em segundo plano (sem piscar) e página inteira intacta ao fundo, sem escurecimento e sem moldura.
- **Recorte inteligente no formato do balão (RGB):** recorta automaticamente o contorno real de balões brancos e coloridos, deixando a arte ao redor transparente para que o balão ampliado pareça saltar naturalmente da página.
- **Zoom ajustável ao vivo:** ajuste rápido de **1,5x até 4,0x** tanto nas configurações quanto direto pelo controle inline **`- 2.5x +`** no menu inferior, com encaixe automático nas bordas da tela.
- **Detecção offline de nova geração com cache persistente:** usa o modelo quantizado **RT-DETR v4** ([`ogkalu/comic-text-and-bubble-detector`](https://huggingface.co/ogkalu/comic-text-and-bubble-detector), `ogkalu-detector-v4-s-int8.onnx`) via ONNX Runtime — 100% offline, com cache persistente por capítulo (páginas já lidas abrem instantaneamente) e indicador **`Loading...`** animado na 1ª análise.
- **Modo Mangá e Modo HQ (Comic):** escolha explícita entre **Mangá** (começa pelo balão superior direito, direita → esquerda) e **HQ / Comic** (começa pelo balão superior esquerdo, esquerda → direita), com reordenação instantânea das páginas abertas.
- **Toque direto no balão (abrir e fechar):** toque diretamente sobre qualquer balão da página para abrir a lupa nele na hora, e toque novamente no balão já ampliado para recolhê-lo suavemente ao estado normal.
- **Menu de navegação + toques por área ao mesmo tempo:** barra inferior ergonômica semitransparente que funciona simultaneamente com as zonas de toque da tela, trazendo **setas grandes nas extremidades esquerda e direita** (toque curto avança/volta balão; **toque longo** pula direto para a página anterior/próxima) e controles centralizados:
  - controle de zoom ao vivo **`- 2.5x +`**;
  - botão com **ícone de balão** para ocultar/reexibir a lupa;
  - botão de **edição manual**.
- **Editor manual completo de balões e ordem (com salvamento local):** corrija facilmente qualquer falha de ordem ou detecção:
  - **Ordem:** toque nos balões na sequência desejada (`1, 2, 3...`);
  - **Adicionar (`+`):** arraste sobre a página para desenhar um balão que o detector não pegou;
  - **Ajustar:** mova qualquer caixa e redimensione pelas **8 alças** nos cantos e bordas;
  - **Remover:** toque em qualquer caixa falsa/duplicada para removê-la;
  - inclui **Desfazer**, **Restaurar automático** e persistência automática por capítulo e página.
- **Efeito realista de virar página (Page Curl):** simulação física de folha de papel dobrando com reflexo suave no verso, brilho cilíndrico e sombra projetada — acompanha a altura do seu dedo (canto superior, meio ou inferior), respeita automaticamente a direção Mangá (direita → esquerda) e HQ (esquerda → direita) e pode ser ligado/desligado em *Geral → Efeito de virar página*.
- **Fundo temático no modo tela cheia (Mangá / HQ):** preenche as margens superior e inferior no modo retrato com arte temática discreta (desfocada e com escurecimento equilibrado), selecionada automaticamente conforme o modo Mangá ou HQ (ativável/desativável nas configurações).
- **Gestos naturais e zoom livre:**
  - **3 toques rápidos** ocultam ou reexibem a lupa — mantendo o estado pausado mesmo ao mudar de página até você reativar;
  - **Pinça** e **toque duplo** continuam totalmente livres para dar zoom normal na página quando quiser apreciar a arte;
  - Ao avançar de página, a lupa prepara automaticamente o **1º balão**; ao retroceder, o **último balão**.
- **Suporte nativo a mangás/HQs locais em PDF:** coloque arquivos `.pdf` na fonte local do Mihon — o app gera a capa automaticamente da 1ª página e renderiza cada página sob demanda em alta nitidez usando o `PdfRenderer` nativo do Android (com cache temporário por capítulo), totalmente compatível com a lupa, o Page Curl e o editor de balões.

### Como ativar no app

1. Abra qualquer mangá, HQ ou PDF no leitor em modo **Paginado**.
2. Toque no centro da tela → ícone de **Configurações** → aba **General**.
3. Ative **Read by speech bubble** e configure ao seu gosto:
   - **Speech bubble reading mode:** `Manga (top-right first)` ou `Comic / HQ (top-left first)`
   - **Speech bubble zoom:** `1.5x` a `4.0x` (também ajustável ao vivo na barra inferior)
   - **Show only the speech bubble, not the page around it**
   - **Speech bubble navigation menu** (barra inferior semitransparente, compatível com zonas de toque)
   - **Tap speech bubble to zoom** (tocar direto no balão para abrir/fechar)
   - **Thematic reader background (Manga / HQ)**
   - **Page curl effect** (*Efeito de virar página*, abaixo de *Animar as transições de página*)

### Branches do repositório

- **`dev`**: branch de desenvolvimento com as novidades mais recentes.
- **`stable`**: checkpoints testados e estáveis (ex.: tags `v1.0-stable`, `v1.1-stable`, `v1.2-stable`).

---

## 🇺🇸 English

### Why this project?

Reading manga and western comics on **small screens** (smartphones) — or text-heavy pages even on **large screens** (tablets) — usually forces constant page zooming and panning, breaking panel composition and reading flow.

This fork adds an **on-device localized speech bubble magnifier**: speech bubbles are detected locally and enlarged at full source resolution **right in place over the original bubble**, leaving the rest of the page unzoomed, undimmed, and unobscured.

### Key features for comfortable reading on small (and large) screens

- **Animated high-resolution bubble magnifier:** decodes only the bubble region at full resolution via `BitmapRegionDecoder` and animates it in place with **smooth pop-out / zoom-out / cross-pop transitions**, **soft 3D drop shadow**, and background LRU prefetching (zero flicker), without changing page zoom or dimming the page.
- **RGB bubble-shape clipping:** masks both white and colored speech bubbles to their real contours so surrounding artwork stays visible.
- **Live adjustable zoom:** adjust magnification from **1.5x to 4.0x** in settings or live via the inline **`- 2.5x +`** control in the bottom bar, automatically clamped inside screen bounds.
- **Offline RT-DETR v4 detection with persistent cache:** runs [`ogkalu/comic-text-and-bubble-detector`](https://huggingface.co/ogkalu/comic-text-and-bubble-detector) (`ogkalu-detector-v4-s-int8.onnx`) locally via ONNX Runtime with per-chapter persistent caching and an animated **`Loading...`** badge on first analysis.
- **Manga mode & Comic/HQ mode:** explicit reading order toggle between **Manga (top-right first, R → L)** and **Comic / HQ (top-left first, L → R)** with instant re-sorting on open pages.
- **Direct tap-on-bubble zoom & dismiss:** tap any speech bubble on the page to magnify it, and tap the currently magnified bubble again to smoothly zoom it back down.
- **Semi-transparent navigation bar + tap zones simultaneously:** thumb-friendly bottom bar that works side-by-side with screen tap zones, featuring **large left/right edge arrows** (short tap moves bubble-by-bubble; **long-press** jumps straight to the previous/next page), inline **`- 2.5x +`** zoom, a **speech-bubble toggle icon**, and the **manual editor** button.
- **Full manual bubble & order editor (persisted per page):** fix detection or ordering mistakes anytime with **Order** (tap in sequence), **Add** (drag a rectangle), **Adjust** (move and resize with 8 handles), **Remove** (tap to delete), **Undo**, and **Auto reset**.
- **Realistic Page Curl transition effect:** hardware-accelerated curved paper turn with subtle back-side artwork bleed-through, cylindrical specular highlight, and cast shadow — tracks your finger's vertical grab corner, adapts to L2R Comic and R2L Manga directions, respects thematic margins, and can be toggled in *General → Page curl effect*.
- **Thematic portrait reader backgrounds (Manga / HQ):** subtle blurred, balanced artwork fills top and bottom full-screen margins automatically based on Manga or Comic mode (toggleable in settings).
- **Unrestricted gestures:** **3 quick taps** pause/resume the magnifier across page turns; **pinch-to-zoom** and **double-tap zoom** stay completely free; moving to the next/previous page automatically targets the first/last bubble.
- **Native local PDF support:** place `.pdf` files in Mihon's local source folder for automatic cover generation and on-demand high-resolution rendering via Android's built-in `PdfRenderer`, fully compatible with bubble detection, magnification, and page curl.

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
- **[ogkalu/comic-text-and-bubble-detector](https://huggingface.co/ogkalu/comic-text-and-bubble-detector)** — modelo RT-DETR v4 ONNX usado na detecção de balões (Apache License 2.0).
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
