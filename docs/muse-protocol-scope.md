# Echo Muse が利用する Gadget SDK の範囲

Meta の `muse-gadget-sdk` に対する仕様追随、公式テストベクター・Python 実装との相互運用検証、および `libmuse_opus.so` / `libmuse_wakeword.so` のビルドは [`nuitsjp/muse-gadget-android`](https://github.com/nuitsjp/muse-gadget-android) リポジトリ側で行う。
`echo-muse` は `settings.gradle.kts` で `com.github.nuitsjp.muse-gadget-android` グループに限定した JitPack リポジトリを宣言し、`app/build.gradle.kts` から `media-rtc`（`core` を推移的に含む）と `wakeword` のバージョンを指定して取り込む。

## 対象

- 通信・認証（Noise XX、Protobuf、BLE Community Pairing v5、VM 選択、Device API、Link、クラッシュレポート送信）、音声・映像通話（24kHz PCM・Opus・ICE-lite STUN・SRTP/SRTCP・MediaCodec H.264 デコード）、アバター同期、効果音再生（`sound.play`）、ウェイクワード推論は `muse-gadget-android` の公開 API を利用する。
- チャット履歴の一括取得、汎用的な端末の遠隔操作、Wi-Fi 設定、他機種のファームウェアは対象外。Echo Muse は `echomuse.health`（利用中の `muse-gadget-android` タグを返す `sdk_version` を含む）、`display.card`、`sound.play`、`device.guide` と以下の端末操作コマンドを公開する（`device.*` は SDK 予約接頭辞のため `device.health` は `echomuse.health` に改名した）。
- `SavedPairing` は `pairing_id` フィールドを必須とする。`pairing_id` を持たない旧形式の `pairing.json` は読み込まれないため、更新後は再ペアリングが必要。

<a id="settings-commands"></a>
## Muse からの設定変更

Echo Show の制御接続で次のコマンドを登録します。設定値を直接指定するため、同じ変更を繰り返してもオンとオフが反転しません。

| コマンド | 引数と動作 |
|---|---|
| `settings.get` | 音量とシステムの画面輝度を取得できる場合は百分率で返し、夜間モード、次の会話モード、ウェイクワードの設定、壁紙の種類も返します |
| `settings.set_night_mode` | `enabled` に真偽値を指定します。通話中は減光しません |
| `settings.set_layout_swap` | `enabled` が `true` なら待機中に時計とアバターを自動で入れ替え、`false` なら時計を左に固定します。初期値は `true` です。`settings.get` の `layout_swap` で確認できます |
| `settings.set_dlna_renderer` | `enabled` が `true` なら Echo Show 内蔵の DLNA オーディオレシーバーを起動し、`false` なら停止します。初期値は `true` です。`settings.get` の `dlna_renderer` で確認できます |
| `settings.set_call_mode` | `mode` に `audio` または `video` を指定します。次の会話から反映されます |
| `settings.set_wake_word` | `enabled` に真偽値を指定します。マイクボタンは引き続き使えます |
| `settings.set_sensitivity` | `level` に `low`、`default`、`high` のいずれかを指定します |
| `wallpaper.set` | `path` に Muse の仮想マシン上の画像を指定します。例として `workspace/sunset.jpg` が使えます |
| `wallpaper.set_slideshow` | `paths` に 2〜6 枚の画像パスを表示順に並べた配列を指定し、壁紙一式を入れ替えます。`interval_minutes` を省略すると現在の間隔を維持します |
| `wallpaper.set_interval` | `interval_minutes` に 1、5、15、30、60、360、720、1440 のいずれかを分単位で指定します。表示中の写真から新しい間隔で再開します |
| `wallpaper.reset` | 登録済みの壁紙をすべて外し、ダッシュボードと休止画面を標準の湖の画像に戻します |
| `dashboard.get` | 各表示欄のエンティティ ID、単位、アイコンを返します |
| `dashboard.set_entity` | `slot` と `entity_id` を指定します。空文字で割り当てを解除できますが、1 件以上は残してください |
| `dashboard.set_icon` | 照明の `slot` と `icon` を指定します。アイコンは `bulb`、`monitor`、`desk`、`ceiling`、`plug`、`power` から選べます |
| `dashboard.set_unit` | センサーの `slot` と `unit` を指定します。自動は `auto`、非表示は `hidden`、換算は画面と同じ単位、独自表記は 6 文字以内です |

センサーの `slot` は `temperature`、`humidity`、`co2`、照明は `light`、`monitor_light`、ウィジェットは `calendar`（カンマ区切りで複数指定可）・`weather`・`media_player` です。例えばモニターライトのアイコンを変更するには、`dashboard.set_icon` に `{"slot":"monitor_light","icon":"desk"}` を渡します。変更には本体での Home Assistant の初期設定が必要です。エンティティ ID は手入力時と同じく形式と種類を検証します。実在しない ID を指定すると値を取得できません。接続先やトークンは返しません。

## Music Assistant 連携（`music.*`）

Home Assistant の設定で Music Assistant 統合が作成した `media_player.*` を選択します。検索時には、このプレイヤーのエンティティ登録情報から `config_entry_id` を取得します。

DLNA の配信元は初期設定で自動取得されます。DLNA が有効な場合、Home Assistant への接続時と再接続時に WebSocket の `network` コマンドで、既定のネットワークアダプターのプライベート IPv4 アドレスを取得します。自動取得には Home Assistant の管理者権限が必要です。ビルド時に配信元を指定する必要はありません。

Music Assistant が別のサーバーにある場合や、権限不足などで配信元を特定できない場合は、本体の設定で `DLNAの配信元` を開き、配信 URL の IPv4 アドレスまたはホスト名を保存します。たとえば `http://192.168.1.20:8097/stream.wav` なら `192.168.1.20` を入力します。手動指定は端末に保存され、同じ画面で `自動` を選ぶと解除されます。

HTTP で音声を取得できるのは、確定した配信元だけです。配信元の変更は次の曲を開くときから適用され、再生中の曲には影響しません。Muse のコマンドからは配信元を取得・変更できません。

| コマンド | 引数と動作 |
|---|---|
| `music.play` | 必須 `query`、任意 `media_type`（`track` / `album` / `artist` / `playlist` / `radio`）、`artist`、`album`、`enqueue`（`play` / `replace` / `next` / `add`）、`radio_mode` を指定して `music_assistant.play_media` を実行します |
| `music.search` | 必須 `query`、任意 `media_type`、`artist`、`album`、`limit`（1〜10）を指定して `music_assistant.search` を実行し、候補と URI を返します |
| `music.pause` / `music.resume` / `music.next` / `music.previous` / `music.stop` | 登録済みの `media_player.*` に一時停止・再生・次へ・前へ・停止を送信します |
| `music.now_playing` | 現在の再生状態、曲名、アーティスト、アルバム、音量（百分率）を返します |

壁紙は `workspace/` 内の静止画を使います。対応形式は JPEG、PNG、WebP で、1 枚あたりの上限は 1 MiB、2400 万画素です。外部 URL は受け付けません。1 枚でも読み込みや保存に失敗したときは従来の壁紙一式を維持します。`settings.get` で登録枚数の `wallpaper_count` と間隔の `interval_minutes` を確認できます。

## 効果音・通知音の再生（`sound.play`）

`muse-gadget-android` の `AndroidSoundPlayer` と `LinkSession.soundPlayCommand` により、`sound.play` コマンドを公開する。

- Muse の VM 上にある MP3 ファイルを `/fs/raw/` 経由で取得して再生する（最大 512 KiB、最長 30 秒）。
- 同時再生は 1 件のみで、再生中の重複要求は `busy` を返す。音声通話開始・制御接続終了・アンペアリング・サービス終了時に `AndroidSoundPlayer.close()` で再生を停止してリソースを解放する。

## メディア再生

LineageOS の「通知へのアクセス」で Echo Muse を許可すると、Android が最優先とするアクティブな MediaSession を操作できる。通知の内容は使用しない。

- `media.play`、`media.pause`、`media.next`、`media.previous` は再生、一時停止、次の曲、前の曲をプレーヤーに要求する。`sent` は操作の送信を示す。
- `media.now_playing` は再生状態と、プレーヤーが提供する曲名・アーティスト名を返す。

いずれも引数は不要。アクティブなセッションがない場合はアプリを起動せずエラーを返す。

## 音量と画面の明るさ

どちらも `percent` に 0〜100 の整数を指定する。

- `audio.set_volume` はメディア音量を最も近い段階に丸め、変更後の音量を返す。0 は消音になる。
- `display.set_brightness` は端末全体の明るさを手動設定に切り替える。0 は最低輝度を表す。夜間減光が有効な間は通話時を除いて減光表示が優先される。

## 操作に必要な権限と Muse への応答

Echo Muse はコマンドを実行するたびに Android の許可状態を確認する。音量変更の `MODIFY_AUDIO_SETTINGS` は通常権限で、利用者の追加操作は不要。明るさは [Settings.System.canWrite](https://developer.android.com/reference/android/provider/Settings.System#canWrite(android.content.Context))、音楽アプリの操作は [NotificationManager.isNotificationListenerAccessGranted](https://developer.android.com/reference/android/app/NotificationManager#isNotificationListenerAccessGranted(android.content.ComponentName)) で確認する。

1. Muse が `link.invoke` で操作を要求する。許可済みなら実行結果を返す。
2. 未許可で Echo Muse が前面にあるときは、対象アプリを指定して「システム設定の変更」または「通知へのアクセス」を開く。開けなかった場合やバックグラウンドでは保留せず、理由を返す。
3. 設定画面を開いた時点で、元の要求と同じ ID の `link.result` を1回返す。`CommandFailure` により `ok: false` とし、`error.code` に `permission_required`、`error.message` に必要な権限と許可して戻るよう案内する依頼を含める。`device.guide` にも操作を繰り返さないよう記載する。Muse が案内を発話するかどうかや発話のタイミングは端末から保証できない。
4. [CommandPermissions.kt](../app/src/main/java/jp/nuits/echomuse/service/CommandPermissions.kt) が操作名、明るさの指定値、ペアリングの識別子、開始時刻をメモリに1件だけ保持する。保留中の同じコマンドや別の権限要求には `error.code = permission_pending` を返し、先の依頼を上書きしない。
5. [MainActivity.onResume](../app/src/main/java/jp/nuits/echomuse/ui/MainActivity.kt) で保留した操作を一度だけ取り出す。2分以内で、同じペアリングが有効かつ許可済みの場合に実行する。未許可や期限切れなら取り消す。アプリのプロセスが終了した場合も保留した操作は残らない。結果は端末に5秒間表示し、Muse に2回目の結果は送らない。

### SDK の調査結果

2026年12月20日に Meta `muse-gadget-sdk` のコミット `31cc6f6c244970e3c8ab7bbda42af8a4b1375822` を確認した。

- [デバイス記述の仕様](https://github.com/meta/muse-gadget-sdk/blob/31cc6f6c244970e3c8ab7bbda42af8a4b1375822/protocols/DEVICE.md#L138-L150) では、コマンド単位の説明を登録し、複数の操作に共通する使い方を `device.guide` に記載できる。Android の許可状態は端末で判定する。
- [Linux 版のコマンド処理](https://github.com/meta/muse-gadget-sdk/blob/31cc6f6c244970e3c8ab7bbda42af8a4b1375822/linux/src/musegadget/link_client.py#L921-L982) は要求 ID に対応する結果を返す。[承認を扱う公式例](https://github.com/meta/muse-gadget-sdk/blob/31cc6f6c244970e3c8ab7bbda42af8a4b1375822/linux/examples/command_guard/README.md#L157-L168) では、実行中のコマンドをユーザーの承認待ちにして再開する手順が定義されていない。そこで通信上の要求は設定画面を開いた時点で完了させ、復帰後の操作を端末側で管理する。2分という期限は Echo Muse が独自に設定している。
- [send_chat](https://github.com/meta/muse-gadget-sdk/blob/31cc6f6c244970e3c8ab7bbda42af8a4b1375822/linux/src/musegadget/link_client.py#L427-L451) は端末からユーザーメッセージとして新しい会話ターンを開始する。`output_modality="voice"` を指定すれば [stream_tts](https://github.com/meta/muse-gadget-sdk/blob/31cc6f6c244970e3c8ab7bbda42af8a4b1375822/linux/src/musegadget/link_client.py#L722-L735) で返信音声を取得できる。進行中のリアルタイム通話に許可結果を挿入して発話を指示する公開手段は確認できなかった。権限の案内にはチャット送信を使わない。

### 実機での確認範囲

Echo Show 5 第2世代（LineageOS 18.1、Android 11）で、検証用の Android Instrumentation からコマンド処理を呼び出した。明るさ変更と曲送りのそれぞれで、対象の設定画面への遷移、重複要求の抑止、許可後の実行、未許可で戻った場合の取り消し、結果表示を確認した。別の画面からもう一度戻っても曲送りは再実行されなかった。

検証時の許可状態は ADB のシェルコマンドで切り替え、曲送りには無音のテスト用 MediaSession を使用した。実際の音声での依頼、Muse の発話、個別の音楽アプリとの組み合わせは未検証。

## VM 休止からの復旧案内

- 接続対象の VM が `vm_state=SUSPENDED` を返したときに限り、[muse.ai](https://muse.ai/) へのログインを案内する。タイムアウトや HTTP 502 だけでは休止と判定しない。Web へのアクセスによる復帰は保証されていない。
- 接続時に HTTP 502・503・504 が返った場合は、デバイストークンで `POST /vm/wake` を試みる。[公式 SDK の変更記録](https://github.com/meta/muse-gadget-sdk/commit/781785734a5991f3ce74875c4de51aef50c6d888) には、この要求がサーバー側で拒否される旨が記載されている。[Issue #701](https://github.com/meta/muse-gadget-sdk/issues/701) では、公式 Web を開いた後に再接続できた例が報告されている。
- 同じ VM への制御接続の登録が成功したら、案内を消して待受に戻る。復帰時にチャット送信や音声再生は行わない。ペアリングの解除・切り替えや接続先 VM の変更時に、以前の休止表示を引き継がない。

## 通信時の制約

以下の制約は `muse-gadget-android` の `MuseTrustManager`、`MuseApi`、`GadgetStateStore`（`refresh` / `wake`）側で実装されている。

- Android が検証した経路の証明書と公開鍵を SHA-256 で照合し、侵害済みのルートを拒否する。公式 PEM の廃止済みルートだけでは追加拒否しない。
- API および WebSocket（`/v1/noise`）のトークン付きリクエストは同一オリジン内のリダイレクトのみ最大5回追跡し、更新用 POST は 307 と 308 のみに限定し、転送時に Proxy-Authorization を除く。更新は直列化し、保存済みトークンを再確認する。更新記録の保存に失敗した場合はリクエストを送信しない。リクエストヘッダーの送信開始前に失敗した場合はすぐ再試行できる。送信開始後の応答未達、応答の解析失敗、更新後の保存失敗、503 を除く 5xx では同じトークンをプロセス内で300秒間再送しない。未送信や503では今回作成した更新記録だけを消す。更新 API が401を返した場合は、更新開始時と同じペアリングだけを解除し、再ペアリングを促す。
- VM 起動は同じペアリングの全経路で30秒以上空ける。再ペアリング時は最低間隔と VM ごとの待機時間をリセットする。401、403、404 は VM ごとに600秒抑止する。429 と 503 は Retry-After を30〜3600秒に制限し、指定がなければ60秒から倍増する。待機時間に最大25%のジッターを加える。上流 Python と異なり Retry-After のない 503 も指数バックオフの対象とする。
