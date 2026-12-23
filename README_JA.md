<p align="center">
  <img src=".github/assets/voicebag.svg" width="112" height="112" alt="VoiceBag のアプリアイコン">
</p>

<h1 align="center">VoiceBag</h1>

<p align="center">
  <strong>Android 向けローカル・マルチモデル音声ワークステーション</strong><br>
  クラウドも外部 GPU も不要。複数のオープンソース音声合成・声質クローンモデルをスマホ単体でオフライン実行
</p>

<p align="center">
  <a href="README_ZH.md">中文</a> · <strong>日本語</strong> · <a href="README.md">English</a>
</p>

<p align="center">
  <a href="https://github.com/Renakoni/VoiceBag/releases/latest"><img src="https://img.shields.io/github/v/release/Renakoni/VoiceBag?style=flat-square&amp;label=release&amp;color=9A4930" alt="最新版"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-59665A?style=flat-square&amp;logo=android&amp;logoColor=white" alt="Android 11 以降">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-655D57?style=flat-square" alt="ARM64">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-AGPL--3.0-6E665F?style=flat-square" alt="AGPL-3.0 ライセンス"></a>
  <br>
  <img src="https://img.shields.io/badge/Runtime-ONNX%20Runtime%20%C2%B7%20ggml%20%C2%B7%20MNN-4B6478?style=flat-square&amp;logo=onnx&amp;logoColor=white" alt="ONNX Runtime・ggml・MNN">
  <img src="https://img.shields.io/badge/GPU-WebGPU%20%C2%B7%20Vulkan%20%C2%B7%20OpenCL-4D6D73?style=flat-square&amp;logo=webgpu&amp;logoColor=white" alt="WebGPU・Vulkan・OpenCL">
  <img src="https://img.shields.io/badge/NPU-Qualcomm%20QNN%20%C2%B7%20Hexagon-5C5675?style=flat-square&amp;logo=qualcomm&amp;logoColor=white" alt="Qualcomm QNN・Hexagon">
</p>

<p align="center">
  <a href="https://github.com/Renakoni/VoiceBag/releases/latest"><strong>APK をダウンロード</strong></a>
  · <a href="https://cnb.cool/Renakoni/VoiceBag">CNB ミラー</a>
  · <a href="#対応モデルとロードマップ">対応モデル</a>
  · <a href="#使い方">使い方</a>
  · <a href="#性能と品質">性能と品質</a>
  · <a href="#ソースからビルド">ビルド</a>
  · <a href="https://github.com/Renakoni/VoiceBag/issues">不具合報告</a>
</p>

VoiceBag は、複数のオープンソース音声合成・声質クローンモデルをひとつのオフラインアプリにまとめた Android 向け音声ワークステーションです。表現コントロール、ストリーミング再生、ローカル HTTP API 連携まで端末単体で完結し、約 5 秒の参照音声と書き起こしから声質をクローンできます。

> [!NOTE]
> 本プロジェクトは Qualcomm Snapdragon 向けに特化して最適化しています。本来のパフォーマンスを引き出すなら Snapdragon 端末がおすすめです。MediaTek Dimensity については……ご武運をお祈りします。単純に作者に Dimensity 端末を買うお金がなく、個別最適化できないだけです。

<p align="center">
  <img src=".github/assets/screenshots/en/create.webp" width="195" alt="音声作成画面">
  <img src=".github/assets/screenshots/en/models.webp" width="195" alt="モデル画面">
  <img src=".github/assets/screenshots/en/voices.webp" width="195" alt="ボイス画面">
  <img src=".github/assets/screenshots/en/community.webp" width="195" alt="コミュニティボイス画面">
  <br>
  <sub>Create speech · Models · My voices · Community voices</sub>
</p>

## 対応モデルとロードマップ

VoiceBag はプラグイン式の推論バックエンド設計を採用しています。各モデルのランタイムやリソースはアプリ内から必要に応じて個別に導入・削除でき、音声ライブラリ、出力機能、QQ ボイス送信、ローカル HTTP API はすべて共通で利用できます。

| モデル | ステータス | 概要 |
|---|---|---|
| [GPT-SoVITS](https://github.com/RVC-Boss/GPT-SoVITS) | ✅ 対応済み | V2 Pro / V2 Pro Plus / V4 / V5 Turbo 対応、クロスリンガル合成、コミュニティボイス閲覧、`.ckpt`・`.pth` 重みの端末内変換 |
| [Ming-TTS 0.5B](https://github.com/inclusionAI/Ming-3.0-tts) | ✅ 対応済み | 93 種類の公式ボイス内蔵、1 音声でのクローン、感情・方言制御、読み上げ指示、ストリーミング再生 |
| [Qwen3-TTS-0.6B](https://github.com/QwenLM/Qwen3-TTS) | ✅ 対応済み | 公式 `0.6B-Base` Q4_K_M 重み、10 言語対応、ゼロショットクローンと直接読み上げ、ストリーミング再生、`.safetensors` 重みの端末内変換 |
| [VoxCPM 1.5](https://github.com/OpenBMB/VoxCPM) | ✅ 対応済み | 公式 `Q8_0` 重み、中国語・英語対応、ゼロショットクローンとデフォルトボイス、44.1 kHz 出力、ストリーミング再生、CFG・サンプリングステップ制御 |
| [CosyVoice3-0.5B-2512](https://github.com/FunAudioLLM/CosyVoice) | ✅ 対応済み | 公式 `0.5B` Q4 重み、9 言語対応、ゼロショットクローンと公式ボイス、読み上げ指示、ストリーミング再生 |
| [OmniVoice](https://github.com/k2-fsa/OmniVoice) | ✅ 対応済み | 公式 `FP16` 重み、9 言語対応、ゼロショットクローン、声質属性・アクセント・方言指示、話速・長さ制御 |
| [IndexTTS-2.5](https://github.com/index-tts/index-tts) | ✅ ソース版で対応 | 5 言語に対応。録音だけで声をクローンし、別の録音の口調を使うか 8 種類の感情を混ぜられます。25〜40 ステップの設定とストリーミング再生に対応 |
| [Fish Audio S1-mini](https://github.com/fishaudio/fish-speech) | 🗺️ 対応予定 | 対応を計画中 |

## 主な機能

- **マルチモデルのオンデマンド拡張**：アプリ本体と推論バックエンドを分離し、必要なモデルのランタイムとリソースだけをアプリ内で導入・削除でき、**Settings → Storage management** から容量も整理できます。
- **完全オフライン・ハードウェア加速**：モデルの準備後はネット接続もクラウド GPU も不要です。WebGPU・Vulkan・OpenCL・QNN GPU 加速に対応し、互換性のある Snapdragon 端末では Qualcomm QNN / Hexagon HTP による NPU ハイブリッド加速も利用できます。
- **公式ボイス・クローン・ローカル重み**：公式ボイスやワンタップのコミュニティボイスを利用できるほか、短い録音からのゼロショット・クロスリンガル合成に対応します。モデル別の感情・方言・読み上げ指示・ストリーミング再生に加え、`.ckpt`・`.pth`・`.safetensors` 重みの端末内変換も備えています。
- **QQ ネイティブボイスメッセージ送信**：生成した音声を添付ファイルではなく、タップしてそのまま再生できる QQ の正規ボイスメッセージとして送信できます。[QQ 送信デモを見る](https://github.com/Renakoni/VoiceBag/blob/main/.github/assets/demo-qq.mp4)
- **ローカル HTTP API**：軽量な `127.0.0.1` サーバーを内蔵。朗読アプリや Tasker から呼び出せるほか、ADB ポート転送を使えば PC からも利用できます。

## デモ

https://github.com/user-attachments/assets/67a03ecb-e05f-4551-a5f9-5caa80f1a1ae

<sub>▶ 33 秒のデモ動画。音声あり・中国語字幕付きで、ロキシーのセリフはすべて Xiaomi 14 上の VoiceBag で生成しています。</sub>

## 使い方

[GitHub Releases](https://github.com/Renakoni/VoiceBag/releases/latest) または [CNB ミラー](https://cnb.cool/Renakoni/VoiceBag/-/releases) から **VoiceBag 1.3.0** をダウンロードします。Android 11 以降の ARM64 端末が必要です。VoxCPM 1.5・CosyVoice3-0.5B・OmniVoice には Android 12 以降が必要で、OmniVoice には Snapdragon QNN GPU も必要です。

CosyVoice3-0.5B・OmniVoice およびアプリ内ガイド、ストレージ管理、アプリ内 CNB ミラーは [1.3.0 正式版](https://github.com/Renakoni/VoiceBag/releases/tag/v1.3.0) に含まれています。現在のアプリ画面は英語と中国語表示に対応しているため、以下の画面名・ボタン名は英語 UI 基準で記載しています。

**IndexTTS-2.5** を使うには、現在のソースからアプリをビルドしてください。公開済みの 1.3.0 APK には含まれていません。**Models** の **Download all** で[ブリッジ](https://github.com/Renakoni/VoiceBag/releases/tag/indextts-runtime-v2)と声のクローン用エンコーダーをインストールし、**Voices** で[重み](https://github.com/Renakoni/VoiceBag/releases/tag/indextts-models-v2)をダウンロードします。プリセット音声はありません。録音を追加するだけで声をクローンでき、書き起こしは不要です。

> [!IMPORTANT]
> ダウンロードに約 3.7 GB、さらにキャッシュ用の空き容量が必要です。まずは 25 ステップで短文を試してください。NPU の初回利用時や新しい長さの区間を処理するときは、コンパイルに数分かかることがあります。

> [!WARNING]
> 1.2.0 以降のバージョンは、1.2.0 より前の旧バージョンへの上書きインストールができません。旧バージョンをお使いの場合は、一度アンインストールしてから導入してください。1.2.0–1.2.5 から更新する場合は、ブラウザーで最新の APK をダウンロードして上書きインストールすると、ローカルのモデルとボイスを保持できます。

### 最初の音声合成まで

以下では **Qwen3-TTS-0.6B** を例に、最初の音声合成までの手順を示します。Android 11 以降で動作し、日本語を含む 10 言語に対応しており、参照音声なしで直接発声できます。

1. **VoiceBag** をインストールして開き、下部タブの **Models** から **Qwen3-TTS-0.6B** を展開し、推論ブリッジと **Audio codec** をインストールします。
2. 下部タブの **Voices** を開き、**Official** 一覧にある **Qwen3-TTS-0.6B** をダウンロードして選択します。
3. 下部タブの **Create** を開き、必要に応じて出力言語を選びます。テキストを入力するか **Sample** をタップし、**Full audio** または **Stream** を選んで **Generate speech** を押します。
4. **Latest audio** に音声が表示されたら再生して確認できます。保存・共有・QQ への送信もそのまま行えます。

各モデルの導入手順、参照音声の入力ルール、合成パラメーターの説明はアプリ内から確認できます。**Models** の各カードにある本アイコンから **Model guide** を、**Create → Advanced settings** のヘルプアイコンから **Parameter guide** を開けます。

### そのほかの使い方

- **声のクローン** には 3〜10 秒の明瞭な録音を使います。**Models** で必要なコンポーネントをインストールし、**Voices** の **Clone voice** でモデルと名前を指定して録音を追加します。モデルが求める場合は書き起こしも入力します。保存した声は **Create** で使えます。
- **ローカルの重みをインポートする**：**GPT-SoVITS** と **Qwen3-TTS-0.6B** に対応しています。**Voices** の **Import voice** でモデル種別を選び、案内に従って `.ckpt` / `.pth` または `config.json` / `.safetensors` を指定すると端末内で変換されます。
- **コミュニティボイスを導入する**：**Models** で GPT-SoVITS の推論ブリッジと **V 2/4/5 shared resources** を入れたあと、**Voices** 右上のストアアイコンから **Community voices** を開いてワンタップで導入できます。

### 中国本土からのダウンロード

中国本土からは [CNB Releases](https://cnb.cool/Renakoni/VoiceBag/-/releases) から APK を直接取得でき、アプリ内のモデルやボイスデータも中国本土向けミラー経由でダウンロードされます。

<details>
<summary><strong>QQ にボイスメッセージを送るための初回設定</strong></summary>

1. Android の開発者向けオプションで「ワイヤレス デバッグ」をオンにします。
2. VoiceBag の **Send to QQ** 画面で **Connect** をタップし、Android に表示された 6 桁のペア設定コードを入力して **Pair and connect** を押します。ペア設定は初回のみ必要です。
3. **Choose contact and send** をタップし、QQ で送信先のチャットを開きます。VoiceBag が仮録音・音声差し替え・送信までを自動で行います。完了するまで QQ の操作は控えてください。

1 件あたりの音声は 60 秒未満にしてください。

</details>

## 性能と品質

スマートフォンの測定にはすべて **Xiaomi 14（Snapdragon 8 Gen 3 / RAM 16 GB）** を使いました。共通の中国語の短文（約 3.5〜5 秒）と長文（約 19〜26 秒）に対し、公式の重みまたは固定のプリセットと乱数シードを使用しました。通常はウォームアップ後、常温でサーマルスロットリングのない状態で構成と長さごとに **10 回** 測定し、**平均 ± 標本標準偏差** を示しています。IndexTTS-2.5 は各組 5 回のうち初回の所要時間を別記し、2〜5 回目を集計しました。

| モデル | 実行パス | 短文 RTF | 長文 RTF | ASR 一致率 |
|---|---|---:|---:|---:|
| GPT-SoVITS V2 Pro Plus | GPU | 0.614 | 0.556 | 99.34% |
| GPT-SoVITS V2 Pro Plus | GPU + NPU | 0.627 | 0.511 | 99.72% |
| GPT-SoVITS V4 | GPU | 1.992 | 1.822 | 100.00% / 100.00% |
| GPT-SoVITS V4 | GPU + NPU | 1.267 | 0.927 | 100.00% / 99.21% |
| GPT-SoVITS V5 Turbo | GPU | 2.038 | 1.816 | 99.72% |
| GPT-SoVITS V5 Turbo | GPU + NPU | 1.313 | 0.954 | 99.62% |
| Ming-TTS 0.5B | GPU | 1.821 | 1.055 | 100.00% / 100.00% |
| Ming-TTS 0.5B | GPU + NPU | 1.599 | 0.574 | 100.00% / 99.89% |
| Qwen3-TTS-0.6B | GPU | 1.105 | 0.781 | 100.00% / 100.00% |
| Qwen3-TTS-0.6B | GPU + NPU | 0.991 | 0.707 | 100.00% / 100.00% |
| VoxCPM 1.5 | GPU | 0.861 | 0.865 | 100.00% / 100.00% |
| VoxCPM 1.5 | GPU + NPU | 0.504 | 0.462 | 100.00% / 100.00% |
| CosyVoice3-0.5B | GPU | 0.730 | 0.610 | 100.00% / 100.00% |
| CosyVoice3-0.5B | GPU + NPU | 0.868 | 0.650 | 100.00% / 100.00% |
| OmniVoice | GPU | 2.917 | 3.436 | 100.00% / 100.00% |
| OmniVoice | GPU + NPU | 0.879 | 1.019 | 100.00% / 100.00% |
| IndexTTS-2.5 | GPU | 6.709 | 5.764 | 100.00% / 100.00% |
| IndexTTS-2.5 | GPU + NPU | 2.708 | 2.738 | 100.00% / 100.00% |

- **RTF（Real-Time Factor）**：推論時間 ÷ 音声の長さ。`1.0` 未満であれば実時間の再生スピードより速く生成できています。
- **ASR 一致率**：オフラインの SenseVoice で文字起こしし、句読点を除いた `(1 − 文字単位の編集距離 ÷ 入力文字数) × 100%` で算出。2 つの値が並ぶ項目は短文 / 長文の順に記載しています。
- **実行パス** は CPU と WebGPU（GPT-SoVITS / Ming-TTS）、Vulkan（Qwen3-TTS）、OpenCL（VoxCPM 1.5 / CosyVoice3-0.5B / IndexTTS-2.5）、QNN GPU（OmniVoice）のいずれかを組み合わせます。対応端末で GPU + NPU を選ぶと Qualcomm QNN または Hexagon HTP による加速を利用できます。

<details>
<summary><strong>GPT-SoVITS 詳細ベンチマーク</strong></summary>

#### 1. スマートフォンと PC（CUDA）の推論時間比較

比較対象には[公式リポジトリ](https://github.com/RVC-Boss/GPT-SoVITS)の CUDA 実装を使用（RTX 3070 Ti Laptop VRAM 8 GB / RAM 16 GB）。公式重みと同一の中国語参照音声で、短文約 4 秒・長文約 22 秒を生成しています。

| モデル | 実装 / 端末 | 短文生成時間（秒） | 短文 RTF | 長文生成時間（秒） | 長文 RTF |
|---|---|---:|---:|---:|---:|
| V2 Pro Plus | GPT-SoVITS · RTX 3070 Ti Laptop | 1.380 ± 0.382 | 0.341 ± 0.089 | 6.153 ± 0.301 | 0.265 ± 0.007 |
| V2 Pro Plus | VoiceBag · GPU | 2.587 ± 0.182 | 0.614 ± 0.043 | 12.637 ± 0.453 | 0.556 ± 0.005 |
| V2 Pro Plus | VoiceBag · GPU + NPU | 2.618 ± 0.927 | 0.627 ± 0.286 | 11.955 ± 0.608 | 0.511 ± 0.007 |
| V4（4 ステップ） | VoiceBag · GPU | 7.767 ± 0.253 | 1.992 ± 0.058 | 41.348 ± 2.913 | 1.822 ± 0.050 |
| V4（4 ステップ） | VoiceBag · GPU + NPU | 5.197 ± 0.284 | 1.267 ± 0.046 | 20.700 ± 1.141 | 0.927 ± 0.018 |
| V5 Turbo | GPT-SoVITS · RTX 3070 Ti Laptop | 1.680 ± 0.326 | 0.416 ± 0.086 | 6.217 ± 0.566 | 0.278 ± 0.021 |
| V5 Turbo | VoiceBag · GPU | 8.173 ± 0.429 | 2.038 ± 0.102 | 40.676 ± 2.589 | 1.816 ± 0.043 |
| V5 Turbo | VoiceBag · GPU + NPU | 5.367 ± 0.301 | 1.313 ± 0.074 | 21.479 ± 0.867 | 0.954 ± 0.021 |

#### 2. 波形の相対誤差と文字起こし一致率

入力とノイズを固定し、スマートフォン GPU + NPU の出力波形と公式 PyTorch FP32 の出力を比較しました。一致率は性能測定で生成した全音声を SenseVoice で文字起こしした結果です。

| モデル | 短文 RMS 誤差 | 長文 RMS 誤差 | 一致率 · 公式 CUDA | 一致率 · スマホ GPU | 一致率 · スマホ GPU + NPU |
|---|---:|---:|---:|---:|---:|
| V2 Pro Plus | 0.2323% | 0.2351% | 99.06% | 99.34% | 99.72% |
| V4（4 ステップ） | — | — | — | 100.00% / 100.00% | 100.00% / 99.21% |
| V5 Turbo | 1.4489% | 0.6537% | 99.25% | 99.72% | 99.62% |

- **V4（4 ステップ）補足**：VoiceBag 1.2.4 と GPT-SoVITS ランタイム v10（カスタム ONNX Runtime）・公式 V4 重みで計測し、48 kHz・モノラル・16-bit PCM WAV で出力しました（GPU / GPU + NPU の音声長：短文 `3.904 ± 0.222` 秒 / `4.104 ± 0.222` 秒、長文 `22.676 ± 1.115` 秒 / `22.320 ± 0.873` 秒）。GPU + NPU パスでは各音響チャンクで Hexagon HTP を 3 ステップ・WebGPU を 1 ステップ実行し、短文 RTF を **36.4%**（`1.992 → 1.267`）、長文 RTF を **49.1%**（`1.822 → 0.927`、リアルタイム超え）短縮しました。全 40 件の正式サンプルでクリッピングは `0` 件、リクエスト開始時の端末温度は `32.9–44.0 °C`（ピーク `44.6 °C`）、Android サーマル状態は終始 `0` でした。
- **相対 RMS 誤差**：`RMS(スマホ波形 − 公式波形) ÷ RMS(公式波形) × 100%`。値が小さいほど公式 FP32 に近い出力です。
- モデルの計算特性やスケジューリングの詳細は[実装と最適化](docs/METHODS_JA.md)を参照してください。

</details>

<details>
<summary><strong>Ming-TTS 0.5B 詳細ベンチマーク</strong></summary>

反復測定には公式の中国語プリセット「`灵小柔`」を使用し、44.1 kHz・モノラル・16-bit PCM WAV で出力しました。

| 実行パス | テキスト | 音声長（秒） | リクエスト総時間（秒） | 推論 RTF | ASR 一致率 |
|---|---|---:|---:|---:|---:|
| GPU | 短文 | 3.57 ± 0.11 | 11.88 ± 0.50 | 1.821 ± 0.068 | 100.00% |
| GPU | 長文 | 19.19 ± 0.40 | 25.70 ± 1.03 | 1.055 ± 0.044 | 100.00% |
| GPU + NPU | 短文 | 3.59 ± 0.11 | 11.20 ± 0.42 | 1.599 ± 0.031 | 100.00% |
| GPU + NPU | 長文 | 19.17 ± 0.30 | 16.42 ± 0.52 | 0.574 ± 0.009 | 99.89% |

- **NPU 加速の効果**：QNN による NPU 加速を有効にすると、長文の平均 RTF が **45.5%** 低下し、リクエストから WAV 完成までの総時間が 25.70 秒から 16.42 秒へ短縮しました。
- **計測の内訳**：推論 RTF はコア推論時間を出力 WAV 長で割った値です。リクエスト総時間にはアプリ側の準備・セッション構築・WAV 書き出しも含まれます（長文では約 5.4 秒）。
- **コールドスタートとキャッシュ**：コールド状態の短文リクエストは GPU で 12.87 秒。NPU の初回コンパイル時は 17.53 秒かかり約 205 MB の QNN キャッシュを生成しますが、2 回目以降はキャッシュを再利用して 11.39 秒まで短縮します。
- **追加検証**：生成した WAV はすべて正常にデコードでき、クリッピングは 0 件でした。NPU パスでの中国語クローンおよび英語プリセットの検証でも、ASR 一致率はいずれも 100.00% でした。

</details>

<details>
<summary><strong>Qwen3-TTS-0.6B 詳細ベンチマーク</strong></summary>

VoiceBag 1.2.3 正式版・公式 Qwen3 ランタイム v6・公式 `Qwen3-TTS-0.6B-Base Q4_K_M` 重みを使用し、フォアグラウンド・画面点灯状態で共通の中国語参照音声（4.325 秒）による ICL 声質クローン（`seed 42`・サンプリング有効）を実施し、24 kHz・モノラル・float32 WAV で出力しました。

| 実行パス | テキスト | 音声長（秒） | リクエスト総時間（秒） | コア推論時間（秒） | 初回 PCM（秒） | 推論 RTF | ASR 一致率 |
|---|---|---:|---:|---:|---:|---:|---:|
| GPU | 短文 | 4.48 ± 0.00 | 5.03 ± 0.03 | 4.95 ± 0.03 | 1.50 ± 0.01 | 1.105 ± 0.006 | 100.00% |
| GPU | 長文 | 22.00 ± 0.00 | 17.31 ± 0.17 | 17.19 ± 0.18 | 1.50 ± 0.01 | 0.781 ± 0.008 | 100.00% |
| GPU + NPU | 短文 | 4.24 ± 0.00 | 4.26 ± 0.07 | 4.20 ± 0.07 | 1.48 ± 0.01 | 0.991 ± 0.017 | 100.00% |
| GPU + NPU | 長文 | 23.68 ± 0.00 | 16.85 ± 0.62 | 16.74 ± 0.62 | 1.48 ± 0.01 | 0.707 ± 0.026 | 100.00% |

- **バックエンドと NPU 加速**：Talker は CPU 4 スレッド（`int8mm` カーネル）、codec は Vulkan（`Vulkan0`）で動作し、GPU + NPU パスでは DAC を Hexagon v75（`HTP0`）へオフロードします。NPU 有効化により短文 RTF は `1.105` から `0.991`（リアルタイム超え）へ、長文 RTF は **9.5%**（`0.781 → 0.707`）低下しました。
- **v6 ランタイムの改善（対 1.2.2 / v5）**：同端末・同入力での比較で、推論 RTF が **11.2%**（GPU 短文）、**9.6%**（GPU 長文）、**14.9%**（GPU + NPU 短文）、**15.5%**（GPU + NPU 長文）改善し、全 4 条件 10/10 で v5 とサンプル単位で完全一致しました。
- **初回クローンと直接読み上げ**：単発の短文計測では、新規プロセス初回クローン（端末キャッシュ再利用）が GPU で総時間 `10.89` 秒（読み込み `1.148` 秒、初回 PCM `4.946` 秒、RTF `1.889`）、GPU + NPU で `7.87` 秒（読み込み `1.067` 秒、初回 PCM `3.559` 秒、RTF `1.498`）。ウォーム状態の参照なし直接読み上げでは初回 PCM `0.320` 秒 / `0.307` 秒、総時間 `4.61` 秒 / `3.76` 秒、RTF `0.799` / `0.651`（GPU / GPU + NPU）でした。
- **追加検証**：全 44 件の生成 WAV（ウォーム 40 件 + 追加 4 件）で SenseVoice の文字編集距離はすべて `0`（一致率 `100.00%`）、最大絶対ピークは `0.5474`・クリッピング `0` 件、表面温度は `31.8–43.7 °C`（Android サーマル状態 `0`）でした。

</details>

<details>
<summary><strong>VoxCPM 1.5 詳細ベンチマーク</strong></summary>

VoiceBag 1.2.4 統合テスト版・VoxCPM 1.5 ランタイム v7・公式 `Q8_0` 重み（CPU 4 スレッド、CFG `2.0`、サンプリングステップ `10`、`seed 12345`）を使用し、フォアグラウンドでの全文合成モードにて共通の中国語参照音声（4.325 秒）と原稿から声質クローンを実施し、44.1 kHz・モノラル・16-bit PCM WAV で出力しました。

| 実行パス | テキスト | 音声長（秒） | リクエスト総時間（秒） | コア推論時間（秒） | 初回 PCM（秒） | 推論 RTF | ASR 一致率 |
|---|---|---:|---:|---:|---:|---:|---:|
| GPU（`CPU + Adreno`） | 短文 | 4.96 ± 0.00 | 4.34 ± 0.16 | 4.27 ± 0.17 | 1.30 ± 0.03 | 0.861 ± 0.034 | 100.00% |
| GPU（`CPU + Adreno`） | 長文 | 24.32 ± 0.00 | 21.15 ± 0.72 | 21.03 ± 0.72 | 1.46 ± 0.02 | 0.865 ± 0.030 | 100.00% |
| GPU + NPU（`CPU + Adreno + HTP`） | 短文 | 4.96 ± 0.00 | 2.57 ± 0.03 | 2.50 ± 0.03 | 0.93 ± 0.01 | 0.504 ± 0.006 | 100.00% |
| GPU + NPU（`CPU + Adreno + HTP`） | 長文 | 25.86 ± 0.20 | 12.05 ± 0.13 | 11.93 ± 0.13 | 1.11 ± 0.02 | 0.462 ± 0.004 | 100.00% |

- **バックエンドと NPU 加速**：両パスとも音声デコードに Adreno OpenCL を使用。Hexagon HTP を有効化すると、長文におけるリクエスト毎の LocDiT パッチ時間中央値の平均が `111.11 ms` から `42.33 ms` へ短縮し、短文 RTF は **41.5%**（`0.861 → 0.504`）、長文 RTF は **46.6%**（`0.865 → 0.462`）低下しました。
- **計測の内訳**：推論 RTF はコア推論時間を生成音声長で割った値です。初回 PCM はコア推論開始からデコーダが最初の音声バッチを返すまでの時間です（対話的なストリーミング再生開始遅延は今回の対象外）。
- **文字起こし・温度検証**：全 40 件の音声でオフライン SenseVoice の文字編集距離はすべて `0`（一致率 `100.00%`）でした。Android サーマル状態は終始 `0` で、本体温度は GPU 群 `31.7–43.4 °C`、GPU + NPU 群 `24.4–37.5 °C`（3 巡後に中断したため再起動・ウォームアップ後に残り 7 巡を計測し、未完了分とウォームアップは除外）。
- **参照音声の境界条件**：v7 の GPU パスでは有効な 100 ms 音声も安全に処理できます（完全音声の出力は v6 とバイト単位で一致）。一方、HTP パスでは約 100 ms の極短音声や破損 WAV でワーカープロセスが異常終了する場合があるため、通常の約 5 秒の参照音声を推奨します。

</details>

<details>
<summary><strong>CosyVoice3-0.5B 詳細ベンチマーク</strong></summary>

VoiceBag 1.2.6（バージョンコード 18）・CosyVoice3 ランタイム v7・公開 `0.5B Q4` 重み（`seed 1986`、Top-K `25`、Top-P `0.8`、話速 `1.0`）を使用し、フォアグラウンド・画面点灯状態でウォームアップ後、共通の中国語参照音声（4.325 秒）と原稿から全文声質クローンを実施し、24 kHz・モノラル・float32 WAV で出力しました。

| 実行パス | テキスト | 音声長（秒） | リクエスト総時間（秒） | コア推論時間（秒） | 初回 PCM（秒） | 推論 RTF | ASR 一致率 |
|---|---|---:|---:|---:|---:|---:|---:|
| GPU（`CPU + Adreno OpenCL`） | 短文 | 4.08 ± 0.00 | 3.05 ± 0.02 | 2.98 ± 0.02 | 2.98 ± 0.02 | 0.730 ± 0.004 | 100.00% |
| GPU（`CPU + Adreno OpenCL`） | 長文 | 21.92 ± 0.00 | 13.50 ± 0.12 | 13.38 ± 0.13 | 7.37 ± 0.11 | 0.610 ± 0.006 | 100.00% |
| GPU + NPU（`CPU + Adreno OpenCL + HTP`） | 短文 | 4.08 ± 0.00 | 3.62 ± 0.03 | 3.54 ± 0.03 | 3.55 ± 0.03 | 0.868 ± 0.007 | 100.00% |
| GPU + NPU（`CPU + Adreno OpenCL + HTP`） | 長文 | 21.92 ± 0.00 | 14.36 ± 0.13 | 14.24 ± 0.13 | 7.58 ± 0.07 | 0.650 ± 0.006 | 100.00% |

- **バックエンドと HTP の比較**：GPU パスでは Adreno OpenCL（MNN）で Flow を、`cosyvoice.cpp` / `ggml` で LLM を実行し、すでに実時間を大きく上回る速度（短文 `0.730` / 長文 `0.610`）を実現しています。HiFT デコーダの一部を Hexagon HTP にオフロードすると平均推論 RTF が短文で **+19.0%**、長文で **+6.5%** 変化するため、Xiaomi 14 では純粋な GPU パスの方が高速です。
- **ウォームアップと計測**：初回 GPU 長文のウォームアップには OpenCL 形状キャッシュ生成のため `44.27` 秒を要しました（本計測から除外。GPU 群は 10 件完了後に中断し、再ウォームアップ後に補完）。初回 PCM はブリッジのリクエスト処理開始から計測し、ウォーム準備時間を含みます。
- **文字起こし・波形・温度検証**：全 40 件でオフライン SenseVoice の文字編集距離合計は `0 / 2120`（一致率 `100.00%`）、最大絶対振幅は `0.5369`・クリッピング `0` 件（`≥ 1.0`）、Android サーマル状態は終始 `0`、本体温度は `33.35–36.71 °C`（GPU）および `34.71–37.65 °C`（GPU + NPU）でした。

</details>

<details>
<summary><strong>OmniVoice 詳細ベンチマーク</strong></summary>

VoiceBag 1.2.6（`faa7c0f`）・OmniVoice ランタイム v6・公式 `FP16` 重みおよびクローンエンコーダ v1・共通 QNN/ORT v1（`32` ステップ、話速 `1.0×`、ガイダンス係数 `2.0`、位置温度 `5.0`、`seed 42`、後処理オン、自動長さ）を使用し、ローカル API 経由で共通の中国語参照音声（4.325 秒）と原稿によるゼロショットクローンを実施し、24 kHz・モノラル・16-bit PCM WAV で出力しました。

| 実行パス | テキスト | 音声長（秒） | リクエスト時間（秒） | 推論時間（秒） | 推論 RTF | ASR 一致率 |
|---|---|---:|---:|---:|---:|---:|
| GPU（`CPU + QNN GPU`） | 短文 | 3.880 ± 0.000 | 11.334 ± 0.332 | 11.316 ± 0.331 | 2.917 ± 0.085 | 100.00% |
| GPU（`CPU + QNN GPU`） | 長文 | 20.000 ± 0.000 | 68.747 ± 1.070 | 68.729 ± 1.070 | 3.436 ± 0.053 | 100.00% |
| GPU + NPU（`CPU + QNN GPU + HTP`） | 短文 | 3.880 ± 0.000 | 3.427 ± 0.006 | 3.412 ± 0.006 | 0.879 ± 0.002 | 100.00% |
| GPU + NPU（`CPU + QNN GPU + HTP`） | 長文 | 20.000 ± 0.000 | 20.401 ± 0.086 | 20.386 ± 0.088 | 1.019 ± 0.004 | 100.00% |

- **NPU 加速の効果**：Hexagon HTP を有効化すると、短文が **3.32 倍**（`2.917 → 0.879`、リアルタイム超え）、1 リクエスト全文の長文（`b384` グラフ・内部 6 分割）が **3.37 倍**（`3.436 → 1.019`、ほぼリアルタイム）高速化しました。
- **計測の内訳**：推論 RTF はアプリ報告値を使用し、推論時間は `RTF × 実際の WAV 長`、リクエスト時間はアプリ報告の `generationDurationMs` です。
- **文字起こし・波形・温度検証**：全 40 件の本計測でオフライン SenseVoice の文字編集距離はすべて `0`（一致率 `100.00%`）・クリッピング `0` 件、各計測前後の Android サーマル状態はすべて `0` でした（`htp-long-06` の 1 回のみサーマル状態 3 のため除外し冷却後に再計測）。リクエスト前バッテリー温度は `38 °C` 未満、本体温度は `37.6–43.7 °C`（GPU）および `33.8–45.7 °C`（GPU + NPU）でした。

</details>

<details>
<summary><strong>IndexTTS-2.5 詳細ベンチマーク</strong></summary>

VoiceBag 1.3.0（バージョンコード 19）をベースにした検証用ビルドと IndexTTS-2.5 v2 のブリッジと重みを使用しました。ローカル API に共通の参照音声（4.325 秒）を渡し、書き起こしなしで声をクローンしました。`25` ステップ、長さ係数 `1.0`、CFG `0.7`、ビーム数 `1`、サンプリング無効、シード `42` です。長文は 1 リクエストで送信し、内部で 2 区間に分割しました。出力は 22.05 kHz モノラル PCM16 WAV です。

| 実行パス | テキスト | 音声長（秒） | リクエスト時間（秒） | 推論時間（秒） | 推論 RTF | ASR 一致率 |
|---|---|---:|---:|---:|---:|---:|
| GPU（`CPU + OpenCL`） | 短文 | 3.913 ± 0.000 | 26.266 ± 0.013 | 26.250 ± 0.014 | 6.709 ± 0.004 | 100.00% |
| GPU（`CPU + OpenCL`） | 長文 | 19.716 ± 0.000 | 113.670 ± 1.184 | 113.649 ± 1.186 | 5.764 ± 0.060 | 100.00% |
| GPU + NPU（`CPU + Hexagon HTP`） | 短文 | 3.913 ± 0.000 | 10.616 ± 0.042 | 10.594 ± 0.048 | 2.708 ± 0.012 | 100.00% |
| GPU + NPU（`CPU + Hexagon HTP`） | 長文 | 19.716 ± 0.000 | 54.006 ± 0.911 | 53.980 ± 0.911 | 2.738 ± 0.046 | 100.00% |

- **初回の所要時間** は GPU で短文 41.177 秒、長文 117.130 秒、NPU 有効時は短文 88.541 秒、長文 217.477 秒でした。端末はコンパイル結果を再利用します。新しい長さの区間では再度コンパイルすることがあります。
- **NPU を有効にすると**、ウォームアップ後の RTF が短文で **59.6%**、長文で **52.5%** 下がりました。各区間の音響モデルの全 25 ステップを HTP で実行しました。長文の測定値には音響モデルとボコーダーを別々に読み込み直す時間も含みます。測定後、成功した読み込み方法を再利用するように変更しました。
- **計測方法** はアプリの `generationDurationMs` をリクエスト時間とし、推論時間を `inferenceRtf × WAV の長さ` で算出しました。表の各行はキャッシュ準備後の 4 回分です。
- **全 20 リクエスト**（各設定 10 回）が完了しました。オフラインの SenseVoice による書き起こしは 1,060 文字で編集距離 0、クリッピングは 0 サンプルでした。Android の熱状態は常に 0、端末の表面温度は 26.5〜45.4 °C でした。

</details>

## ソースからビルド

JDK 21、Android SDK 37（NDK・CMake を含む）、Python 3.12 以降が必要です。

```powershell
git clone https://github.com/Renakoni/VoiceBag.git
cd VoiceBag/Android
.\gradlew.bat :app:assembleDebug
```

`:app:assembleDebug` はアプリ本体をビルドし、各モデルの推論バックエンドはアプリ内から Releases 経由でオンデマンド取得します。WebGPU 対応の GPT-SoVITS バックエンドを自前でパッケージングする場合は、カスタム ONNX Runtime をビルドし（[ビルドスクリプト](tools/build_ort_webgpu.ps1)・[パッチ](Android/model/gptsovits/patches)）、`:model:gptsovits:bundleDebugBridge` または `:model:gptsovits:bundleReleaseBridge` 実行時に `-PvoiceboxOrtAar=<AAR のパス>` を指定してください（未指定の場合は CPU 推論版になります）。

## 不具合報告と貢献

[Issue](https://github.com/Renakoni/VoiceBag/issues) や [Pull Request](https://github.com/Renakoni/VoiceBag/pulls) を歓迎します。不具合を報告する際は、アプリバージョン、端末名、使用モデル、再現手順を添えていただけると助かります。

## クレジットとライセンス

以下のオープンソースプロジェクトと開発者の皆様に感謝します。

- モデル・推論基盤：[GPT-SoVITS](https://github.com/RVC-Boss/GPT-SoVITS)、[Ming-3.0-tts](https://github.com/inclusionAI/Ming-3.0-tts)、[Qwen3-TTS](https://github.com/QwenLM/Qwen3-TTS)、[VoxCPM](https://github.com/OpenBMB/VoxCPM)、[VoxCPM.cpp](https://github.com/bluryar/VoxCPM.cpp)、[CosyVoice](https://github.com/FunAudioLLM/CosyVoice)、[cosyvoice.cpp](https://github.com/Lourdle/cosyvoice.cpp)、[OmniVoice](https://github.com/k2-fsa/OmniVoice)、[ggml](https://github.com/ggml-org/ggml)、[MNN](https://github.com/alibaba/MNN)、[Genie-TTS](https://github.com/High-Logic/Genie-TTS)、[RinStel Android](https://github.com/RinStel/Genie-TTS-Android)、[gsv.cpp](https://github.com/KakaruHayate/gsv.cpp)
- [IndexTTS-2.5](https://github.com/index-tts/index-tts) には [bilibili モデル使用許諾契約](https://github.com/Renakoni/VoiceBag/releases/download/indextts-models-v2/IndexTTS-LICENSE.txt) が適用されます。ブリッジは [audio.cpp](https://github.com/0xShug0/audio.cpp) と[モバイル向けモデル](https://github.com/Renakoni/VoiceBag/releases/download/indextts-models-v2/model-sources.json)を使用しています。
- UI・コンポーネント参考：[Microsoft Fluent UI Android](https://github.com/microsoft/fluentui-android)、[NextVol](licenses/NextVol-Apache-2.0.txt)
- デモ動画のロキシーの声には、[Shinowing](https://github.com/Shinowing) 氏による [Shinowing_AI_model](https://github.com/Shinowing/Shinowing_AI_model) を使用しました。モデルの公開に感謝します。

VoiceBag 独自のコードおよび改変部分は [GNU AGPL-3.0](LICENSE) で公開しています。

サードパーティ製コンポーネントにはそれぞれの著作権とライセンスが適用されます。詳細は [licenses](licenses)、[アプリ](Android/app/src/main/cpp/third_party)・[共通音声処理](Android/core/src/main/cpp/third_party)・[GPT-SoVITS](Android/model/gptsovits/src/main/cpp/third_party) のネイティブ依存ディレクトリ、およびアプリ・ブリッジ内の `*-licenses` を参照してください。該当依存ライブラリの対応ソースはリリースに添付しています。
