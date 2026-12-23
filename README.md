# echo-muse-ha

[nuitsjp/echo-muse](https://github.com/nuitsjp/echo-muse) のフォークです。主にHome Assistantとの連携機能を追加しています（Echo Show 5第一世代で動作確認済み）
## 変更点
<img width="960" height="480" alt="echo" src="https://github.com/user-attachments/assets/99439b42-2ed1-4a6d-8849-c7a062493d13" />

- **待機画面のレイアウトの変更**
  - 左側に時計・日付と室温・湿度・CO₂ を並べ、右側に Muse のアバターと2つの照明スイッチ、接続状態を示す点を配置しています
  - 下部の「タップして話す」ボタンをマイクアイコンに変えました
  - 時計をタップしても設定画面を開けるようにしています
  
- **Home Assistant との連携機能と設定画面の追加**（`app/src/main/java/jp/nuits/echomuse/home/`、`ui/`）
  - REST API で機器を検索し、WebSocket で状態を同期しながら照明（`light` / `switch`）を操作できます
  - センサーの単位換算や独自表記の指定、照明ボタンのアイコン変更（6種類）に対応しています
  - 接続先とトークンは Android Keystore で暗号化して保存します
  - Muse が休止している間も照明を操作できるようにしています
    - 休止案内画面の左上に「ダッシュボードに戻る」を追加しており、戻ったあともアバターをタップすれば復帰案内を再表示できます
   
- **軽量化**
  - 設定画面を開いている間は待機動画を止めるようにしています
  - アバター画像を縮小して読み込むようにし、静止画がないときは動画の先頭フレームを表示します
  - 時計やモーションの更新ループを減らしました

### 焼き付き防止の設定

初期設定では、待機中に5〜10分ごとに時計とアバターの位置が左右で入れ替わります。時計を左側に固定するには、本体の設定で「時計とアバターの自動入れ替え」をオフにします。Muse からも変更でき、再起動後も設定が残ります。オフにしても、焼き付き防止のために30秒ごとに表示を数ピクセルずらす動作は続きます。

### Muse からの設定変更

ペアリング済みの Muse に、例えば「Echo Show の夜間モードをオンにして」「Hey Muse の感度を高にして」「次の通話を映像にして」と依頼できます。既存の Muse Gadget SDK の接続を使うため、追加のサーバーは不要です。接続を確認するには、Muse のチャットで「Echo Show の settings.get を実行して、現在の設定を教えて」と依頼します。

夜間モード、通話モード、ウェイクワードの有効・無効と感度は、画面と Muse のどちらから変更してもアプリの再起動後に復元されます。夜間モードによる減光は通話中には適用されません。通話モードは次の通話から、感度は次の待ち受けから反映されます。ウェイクワードをオフにした後も、マイクボタンで通話を始められます。

壁紙やダッシュボードの変更にも対応しています。[コマンドと引数の一覧](docs/muse-protocol-scope.md#settings-commands)を参照してください。Home Assistant の接続先や認証情報の登録、ペアリングの変更は本体で行います。

### 壁紙の変更

本体の設定から壁紙を開き、写真に＋が付いたアイコンで最大 6 枚まで追加します。右側のサムネイルをタップするとプレビューが切り替わり、選択中のサムネイルの × でその写真を外せます。時計アイコンの横の時間をタップすると切り替え間隔を選べます。

上部のチェックマークで変更を保存します。右上の × で閉じると変更を破棄します。元の湖の画像に戻すには、左回りの矢印をタップして保存します。

1 枚の場合は固定表示になり、2 枚以上の場合は登録順に繰り返し表示します。切り替え間隔は 1 分、5 分、15 分、30 分、1 時間、6 時間、12 時間、24 時間から選べます。初期値は 30 分です。ダッシュボードと Muse の休止画面で同じ壁紙を使います。通話や再起動の後は、保存時刻から計算した位置で再開します。

Muse のチャットで複数の写真を添付して、Echo Show の壁紙をこの 6 枚に変更し、1 時間ごとに切り替えるよう依頼することもできます。Muse 側で各画像を 1 MiB 以内にして `workspace/` に保存し、`wallpaper.set_slideshow` を実行する必要があります。

画像は中央を基準に切り抜き、最大 1094 × 548 ピクセルに縮小してアプリ内に保存します。焼き付き防止のために背景が左右に動くので、見せたい部分が中央にある横長の写真が適しています。

Mac から画像を転送する場合は、`adb devices` に表示された Echo Show の接続先を指定し、本体のダウンロードフォルダにコピーしてから画像を選びます。接続先と画像のパスは使用環境に合わせて変更してください。

```sh
adb -s 192.0.2.10:5555 push ~/Pictures/wallpaper.jpg /sdcard/Download/wallpaper.jpg
```

### Home Assistant の設定方法
<img width="960" height="480" alt="image" src="https://github.com/user-attachments/assets/7c1f857a-36bf-4e09-afd1-2e0785a3402c" />

![Home Assistant の設定例。室温・湿度・CO₂濃度と、照明・モニターライトのエンティティを選択した画面](docs/images/home-assistant-settings.png)

画像の接続先とエンティティ ID は設定例です。

1. アバター側の画面上隅にある色付きの点、または設定画面右上の「Home Assistant」から設定を開きます
2. 接続先 URL（HTTPS / WSS のみ対応。例：`https://ha.example.org`、`wss://ha.example.org/api/websocket`）と長期アクセストークンを入力します
3. 室温・湿度・CO₂・照明2つの各欄で、一覧から機器を検索して選ぶか、エンティティ ID を直接入力します（1件以上必須です。使わない欄は空欄のままで問題ありません）
4. 必要に応じて表示単位やアイコンを選んで保存します。点が緑に変われば接続できています。青灰は未設定、黄は接続中、赤はエラーを示します

- 同じ接続先で機器や表示だけを変える場合は、トークン欄を空のまま保存できます
- センサーの単位は自動・非表示のほか、単位換算（室温は °C・°F・K、湿度は %・‰、CO₂ は ppm・ppb・%）や6文字以内の独自表記を指定できます

### Home Assistant の通知を自動で読み上げる

スマートフォンに通知を送るときに、Home Assistant から Echo Muse にも本文を送れます。既存の通知をそのまま使う場合は、Home Assistant に新しいオートメーションを1件追加します。次の例では、端末の通知アクションが `notify.mobile_app_iphone`、日本語に対応する音声合成エンティティが `tts.example` であると仮定しています。両方を実際の環境に合わせて変更してください。クラウド型の音声合成を指定すると、通知本文がそのサービスに送信されます。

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

- 送信時に転送するため、スマートフォンへの到着確認は不要です。特定の通知だけを読み上げる場合は、上のオートメーションを使わず、対象の通知アクションと並べて `echo_muse_announce` イベントを発行してください。
- Echo Muse は既存の WebSocket で専用イベントを購読します。カスタムイベントを購読できるトークンが必要です。購読が拒否されても、センサーと照明の操作は継続します。
- Home Assistant の [音声合成 API](https://www.home-assistant.io/integrations/tts/#post-apitts_get_url) に日本語を指定し、本体のメディア音量で再生します。本文は先頭300文字までで、アプリは本文と音声をファイルに保存しません。
- Muse との会話を始めると、再生中の音声を停止し、待機中の通知も破棄します。接続中を含め、会話中に届いた通知は終了後も読み上げません。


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
