# echo-muse-ha

[nuitsjp/echo-muse](https://github.com/nuitsjp/echo-muse) のフォークです。主にHome Assistantとの連携機能を追加しています（Echo Show 5第一世代で動作確認済み）

## 変更点

![待機画面（時計・センサー・照明スイッチ・ミニプレーヤー）](docs/images/echo-show-dashboard.png)

![待機画面（予定・天気）](docs/images/echo-show-widgets.png)

![待機画面（音楽プレーヤー・音量調整）](docs/images/music_player.png)

- **待機画面・通話画面のレイアウト変更**
  - 左側に時計・日付と室温・湿度・CO₂、右側に Muse のアバターと2つのすりガラス調照明スイッチ、接続状態を示す点を配置しています
  - 待機画面を上下にスワイプすると、アバターと下部ボタンを固定したまま、2ページ目（予定・天気）と3ページ目（音楽プレーヤー・音量調整）に切り替えられます
  - 音楽プレイヤー（`media_player.*`）を設定しているときは、1ページ目の照明ボタン2つがコンパクトになり、隣にミニプレーヤーが常駐します（曲名タップで3ページ目へ移動します）
  - 下部の「タップして話す」ボタンをマイクアイコンに変更し、時計をタップしても設定画面を開けるようにしています
  - 本体設定や Muse から「時計とアバターの自動入れ替え」をオフにして、時計を左側に固定できるようにしました（オフにしても、焼き付き防止のため30秒ごとに表示を数ピクセルずらす動作は継続します）
  - 通話画面にも待機画面と同じ壁紙を表示し、待機画面でのアバターの左右位置に合わせてアバターと字幕・操作ボタンを配置しています（上部のラベルを非表示にして字幕領域を広げました）
  - 設定画面の一覧に「壁紙」「Home Assistant」を統合し、リセット・消去・再ペアリング操作に確認ダイアログを追加しました

- **Home Assistant との連携機能と設定画面の追加**（`app/src/main/java/jp/nuits/echomuse/home/`、`ui/`、`audio/`）
  - REST API で機器を検索し、WebSocket で状態を同期しながら照明（`light` / `switch`）を操作できます
  - センサーの単位換算や独自表記の指定、照明ボタンのアイコン変更（6種類）に対応しています
  - 複数カレンダー（`calendar.*`）の予定を時系列で統合表示でき、当日の終了済み予定はグレーアウトで残ります（全件終了時は先頭を強調せず同じ行サイズで表示されます）
  - 天気（`weather.*`）の現在状態・気温および日次予報（最高／最低気温・降水確率）の表示に対応しています
  - Music Assistant 連携に対応しており、Muse に話しかけて Apple Music などの曲・プレイリストを検索・再生したり、待機画面のミニプレーヤーや3ページ目の音楽プレーヤーから操作できます
  - Echo Muse 自体に軽量な DLNA オーディオレシーバーを内蔵しているため、別アプリを追加せずに Echo Show を Music Assistant のスピーカーとして登録できます（ストリーミング WAV 再生にも対応し、設定画面や Muse からオン／オフを切り替えられます）
  - 音楽の再生中に「Hey Muse」で会話を開始すると自動で一時停止され、会話終了後に自動で再開されます（会話中に停止や選曲を行った場合はその操作が優先されます）
  - 接続先とトークンは Android Keystore で暗号化して保存されます
  - Muse が休止している間も照明を操作できるようにしています
    - 休止案内画面の左上に「ダッシュボードに戻る」を追加しており、戻ったあともアバターをタップすれば復帰案内を再表示できます
  - Home Assistant の通知イベントを受信して、音声合成で自動読み上げできるようにしました

- **壁紙の変更とスライドショー**
  - 待機画面・通話画面・Muse の休止画面の壁紙を、最大6枚まで登録して自動で切り替えられます

- **Muse からの設定変更と設定の永続化**
  - ペアリング済みの Muse に「Echo Show の夜間モードをオンにして」「Hey Muse の感度を高にして」「次の通話を映像にして」のように依頼して、端末や壁紙・ダッシュボードの設定を変更できます（[コマンドと引数の一覧](docs/muse-protocol-scope.md#settings-commands)）
  - 夜間モード、会話モード、ウェイクワード、自動入れ替え、DLNA レシーバーの各設定は、アプリを再起動しても復元されます
  - Home Assistant の接続先・認証情報の登録、DLNA の配信元指定、ペアリング変更は本体側で行います

- **軽量化**
  - 設定画面を開いている間は待機動画の再生が停止されます
  - アバター画像は縮小して読み込まれ、静止画がないときは動画の先頭フレームが表示されます
  - 時計やモーションの更新ループを削減しました
  - 待機中に Muse との通話用接続をあらかじめ確立・更新しておき、呼びかけ時の接続待ちを短縮しています

### Home Assistant の設定方法

![Home Assistant の設定例](docs/images/home-assistant-settings.png)

1. アバター側の画面上隅にある色付きの点、または設定一覧の「Home Assistant」から設定を開きます
2. 接続先 URL（HTTPS / WSS のみ対応。例：`https://ha.example.org`、`wss://ha.example.org/api/websocket`）と長期アクセストークンを入力します
3. 室温・湿度・CO₂・照明2つ・カレンダー（複数選択可）・天気・音楽プレイヤーの各欄で、一覧から機器を検索して選択するか、エンティティ ID を直接入力します（1件以上必須です。不要な欄は空欄のままで問題ありません）
4. 必要に応じて表示単位やアイコンを選択して保存します。点が緑に変われば接続完了です（青灰は未設定、黄は接続中、赤はエラー）

- 同じ接続先で機器や表示だけを変更する場合は、トークン欄を空のまま保存できます
- センサーの単位は自動・非表示のほか、単位換算（室温は °C・°F・K、湿度は %・‰、CO₂ は ppm・ppb・%）や6文字以内の独自表記を指定できます
- カレンダーの予定は接続時・状態変化時・10分ごとの定期更新に加え、予定画面へスワイプした際にも自動で取得されます

### Music Assistant 連携の設定

1. 本体の設定で「Echo Show を音楽スピーカーにする（DLNA）」がオンになっていることを確認し、Music Assistant 側の Player Providers で DLNA を有効にします（Echo Show が「Echo Muse」として検出されます）
2. Home Assistant 側で Music Assistant 統合を連携したあと、Echo Muse の Home Assistant 設定の「音楽プレイヤー」欄で Music Assistant が作成した `media_player.*` を選択して保存します
3. DLNA の HTTP 音声配信元は、Home Assistant 接続時に既定ネットワークアダプターのプライベート IPv4 アドレスが自動で取得されます（管理者権限が必要です）

- Music Assistant を別のサーバーで運用している場合や、権限不足などで自動取得できない場合は、本体設定の「DLNAの配信元」から配信元の IPv4 アドレスまたはホスト名を手動で指定できます（同じ画面で「自動」に戻せます）
- HTTP による音声取得は確定した配信元ホストのみに制限されます
- Muse からの検索・再生・操作コマンドの詳細は [仕様ドキュメント](docs/muse-protocol-scope.md) に記載しています

### Home Assistant 通知の自動読み上げ

Home Assistant から `echo_muse_announce` イベントを発行すると、Echo Muse で通知本文を読み上げられます。スマホへの既存通知をそのまま転送する場合は、次のようなオートメーションを追加します（`notify.mobile_app_iphone` と `tts.example` は環境に合わせて変更してください）。

```yaml
alias: iPhoneへの通知をEcho Museに転送
triggers:
  - trigger: event
    event_type: call_service
    event_data:
      domain: notify
      service: mobile_app_iphone
actions:
  - event: echo_muse_announce
    event_data:
      engine_id: tts.example
      message: >-
        {% set msg = trigger.event.data.service_data.get('message') | default('', true) | string | trim %}
        {{ msg[:300] if msg not in ['clear_notification', 'request_location_update', 'TTS', 'delete_alert', 'remove_channel'] and not msg.startswith('command_') else '' }}
mode: parallel
max: 4
trace:
  stored_traces: 0
```

- 特定の通知だけを読み上げたい場合は、上のオートメーションは使用せず、対象の通知アクションとあわせて `echo_muse_announce` イベントを発行してください
- カスタムイベントを購読できるトークンが必要です（拒否されてもセンサー表示と照明操作は継続して動作します）
- Home Assistant の [音声合成 API](https://www.home-assistant.io/integrations/tts/#post-apitts_get_url) で日本語音声が生成され、本体のメディア音量で再生されます（先頭300文字まで）
- Muse と会話を開始すると再生中の読み上げは停止され、待機中や会話中に受信した通知は破棄されます

### 壁紙の変更

![壁紙の設定画面](docs/images/echo-show-wallpaper-settings-album.png)

1. 本体の設定から壁紙を開き、写真に `＋` が付いたアイコンから画像を最大6枚まで追加します
2. 右側のサムネイルをタップしてプレビューを切り替え、選択中の `×` で削除できます。時計アイコン横の時間から切り替え間隔（1分〜24時間、初期値は30分）を選択できます
3. 上部のチェックマークで保存します（元の湖の画像に戻す場合は左回りの矢印をタップして保存します）

- 1枚だけ登録すると固定表示され、2枚以上なら登録順に切り替わります（待機画面・通話画面・休止画面で共通です）
- 画像は中央基準で切り抜かれ、最大 1094 × 548 px に縮小して保存されます。焼き付き防止で背景が左右に移動するため、見せたい部分が中央にある横長の写真が適しています
- Muse のチャットに画像を添付して変更を依頼することもできます（[コマンドと引数の一覧](docs/muse-protocol-scope.md#settings-commands)）(**壁紙の設定はmuseに依頼した方が圧倒的に楽です**)

---

[Echo Muse](https://echo-muse.dev/) · [開発ノート・AI 用プロンプト](https://echo-muse.dev/notes) · [RSS](https://echo-muse.dev/rss.xml) · [更新情報（JSON・プロンプトなし）](https://echo-muse.dev/updates.json)

Amazon Echo Show 5（第2世代 / `C76N8S` / コードネーム `cronos`、LineageOS 18.1）上で Meta の [muse-gadget-sdk](https://github.com/meta/muse-gadget-sdk) プロトコルおよび「Hey Muse」ウェイクワードエンジンをネイティブ動作させ、Alexa のようにハンズフリー音声対話とリアルタイム字幕・公式アバター表示を行う Android スマートディスプレイ実装です。

## 構成

このリポジトリーでは Android アプリを開発します。サイト（echo-muse.dev）と開発ノートの記事は別のリポジトリーで管理しています。

Muse Gadget プロトコル（BLE Community Pairing v5、`Noise_XX_25519_AESGCM_SHA256` 多重化トランスポート、Device API、リアルタイム音声／動画通話、公式アバター同期、`sound.play` MP3 再生、MediaCodec H.264 デコーダー）および「Hey Muse」ウェイクワードエンジン（`libmuse_opus.so` / `libmuse_wakeword.so`、`arm64-v8a`・`armeabi-v7a` 両 ABI 同梱）は、JitPack 経由で [`muse-gadget-android`](https://github.com/nuitsjp/muse-gadget-android) の `media-rtc` / `wakeword` モジュールを利用します。

| パス | 役割 |
| --- | --- |
| `app/src/main/java/jp/nuits/echomuse/audio/` | Echo Muse 固有の 24kHz モノラル `AudioRecord` マイク入力（`AndroidMic24kCapture`）、24kHz PCM 合成チャイム（`EarconPlayer`：検知・接続完了・終了） |
| `app/src/main/java/jp/nuits/echomuse/service/` | 常駐 ForegroundService（`EchoMuseService`）、音量・明るさ・メディア再生・表示カード・端末状態（`echomuse.health`）・`sound.play` のコマンド連携、`CommandPermissions`、`MediaControls`、ADB 制御用 `AdminCommandReceiver`（`android.permission.DUMP` 保護） |
| `app/src/main/java/jp/nuits/echomuse/ui/` | Echo Show 5 の 960×480 横長タッチ画面向け UI（四辺外周シグナルフレーム＋左右2カラム構成、焼き付き防止モーション、夜間減光モード） |
| `scripts/set-sdk-token.ps1` | PC から ADB 経由で SDK トークン（`mgst_...`）の登録と BLE ペアリング受付開始を行う補助スクリプト |
| `scripts/gpio-privacy-button.kl` | 本体上部マイクミュートボタン（`gpio-privacy-button` / `key 116`）が `Generic.kl` で `POWER`（画面消灯・ロック）に割り当てられるのを防ぎ、`WAKEUP` に分離するためのキーレイアウト定義（`/system/usr/keylayout/gpio-privacy-button.kl`） |

## Echo Muse に通信部品を導入する

今のプロジェクトをバックアップし、別フォルダーでビルドした公式の最新版を Echo Show に上書きインストールします。**カスタマイズは自動では引き継がれません。** 独自機能は、公式版の動作を確認してから STEP 2 でバックアップから戻します。

| 手順 | 対象 | 内容 | 依頼先 |
| --- | --- | --- | --- |
| [STEP 1](https://echo-muse.dev/notes/muse-gadget-android#step-1) | 通信部品を初めて使う方 | バックアップして公式版に入れ替える | コーディング AI |
| [STEP 2](https://echo-muse.dev/notes/muse-gadget-android#step-2) | カスタマイズがある方 | 独自機能を戻す | STEP 1 と同じコーディング AI |
| [STEP 3](https://echo-muse.dev/notes/muse-gadget-android#step-3) | 通知を希望する方 | 更新通知を登録する | [Muse](https://muse.ai/) |

各ステップのリンク先で依頼文をコピーできます。通信部品を導入済みで、通知だけ登録したい方は STEP 3 へ進んでください。

**STEP 1 で署名が異なる場合はアンインストールせず、以前と同じ署名でビルドしてください。** アンインストールするとペアリング情報が消え、コードのバックアップからは復元できません。

公式版で接続・通話・「Hey Muse」・効果音を確認したら、カスタマイズがある方は STEP 2 に進みます。戻した機能を実機で確認するまで、バックアップを保管してください。カスタマイズがない方は STEP 1 で導入完了です。

## ビルドとテスト

`app/build.gradle.kts` で JitPack 上の `com.github.nuitsjp.muse-gadget-android:media-rtc` および `wakeword`（`arm64-v8a` / `armeabi-v7a` 両 ABI 同梱）を参照しているため、Android NDK によるローカルネイティブビルドなしで単体テストと APK ビルドを実行できます。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

配布版の実機テストには署名済みの Debug APK を使います。既存のアプリと署名が違うと上書きできません。アンインストールするとペアリング情報も消えるため、以前と同じ署名でビルドできるか確認してください。

プロトコル実装やネイティブライブラリ（`libmuse_wakeword.so` / `libmuse_opus.so`）の更新・相互運用テストは [`nuitsjp/muse-gadget-android`](https://github.com/nuitsjp/muse-gadget-android) リポジトリー側で行います。開発者が Echo Show 5 の実機で動作を確認してから正式に公開します。

初めて SDK を導入するときは、[最新正式版](https://github.com/nuitsjp/muse-gadget-android/releases/latest)のタグを `app/build.gradle.kts` の `museGadgetSdkVersion` に設定します。導入済みの SDK を更新するときは、[SDK のリリース一覧](https://github.com/nuitsjp/muse-gadget-android/releases)で現在の版より新しい各版の「更新手順」を古い順に確認してください。

## 初回セットアップ（Muse アプリとのペアリング）

1. [gadgets.muse.ai/settings/sdk-tokens](https://gadgets.muse.ai/settings/sdk-tokens) で SDK トークン（`mgst_...`、48文字）を発行します。
2. Echo Show 5 を USB（または同一 LAN のワイヤレス ADB）で接続し、以下を実行してトークン登録と BLE ペアリング受付（10分間）を開始します（本体画面から直接入力することも可能です）。

```powershell
pwsh scripts/set-sdk-token.ps1 mgst_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx -OpenPairing
```

3. スマートフォンの **Muse** アプリを開き、**Settings > Devices > Developer mode** で **Allow community devices** を有効にします。
4. **Settings > Devices > ＋ (Add Device)** から、Echo Show 5 の画面に表示されている **`MuseGadgetXXXXXX`** を選択し、案内される現在の Wi-Fi 接続を選んで完了します。

ペアリング完了後は待機時計画面に移行し、**「Hey Muse」** と話しかけるか画面の **「タップして話す」** を押すだけでリアルタイム音声対話が始まります。

## 音量・明るさ・音楽アプリの操作

Echo Muse を画面に表示した状態で依頼します。最初の利用時に Android の設定が開いたら、必要な権限を確認して Echo Muse への許可を選び、「戻る」で **2分以内** にアプリへ戻ってください。保留した操作を一度だけ実行し、結果を画面に表示します。許可せずに戻ると操作は取り消されます。

| 依頼の例 | 必要な設定 |
| --- | --- |
| 「音量を30%にして」 | 追加の許可は不要です。 |
| 「画面の明るさを40%にして」 | 「システム設定の変更」を許可します。端末全体の明るさが手動設定になります。 |
| 「音楽を止めて」「次の曲にして」「今の曲は何？」 | 「通知へのアクセス」を許可します。再生セッションのある音楽アプリが必要です。Echo Muse は通知本文を読み取ったり送信したりしません。 |

設定から戻った後の結果は端末に表示されます。詳しくは [権限の確認と Gadget SDK の調査結果](docs/muse-protocol-scope.md#操作に必要な権限と-muse-への応答) を参照してください。

## Muse が休止したとき

「Muse は休止中です」と表示されたら、スマートフォンか PC で [muse.ai](https://muse.ai/) を開き、ペアリングに使ったアカウントでログインしてください。VM が復帰すると Echo Muse が自動で再接続します。

再接続すると案内が消え、そのまま待受画面に戻ります。ガジェット単独で復帰できない現象は [Muse Gadget SDK の Issue #701](https://github.com/meta/muse-gadget-sdk/issues/701) でも報告されています。

## 電波法・運用上の注意

- LineageOS 導入時に `/system/vendor/build.prop` へ `ro.boot.wificountrycode=JP` を設定し、`Wifi Country Code = JP` で動作させています。
- 5GHz 帯の屋外・親機制限を避けるため、端末の Wi-Fi テザリング（SoftAP）機能は使用しないでください。

## ライセンス

本リポジトリーのコードは [MIT License](LICENSE) の下で公開されています。[`muse-gadget-android`](https://github.com/nuitsjp/muse-gadget-android) 経由で組み込まれるネイティブライブラリおよび依存ライブラリの著作権表示・ライセンス条件については [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) を参照してください。
