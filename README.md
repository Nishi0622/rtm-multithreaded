# rtm-multithreaded

[![MCVer](https://img.shields.io/badge/Minecraft-1.7.10-brightgreen)](https://www.minecraft.net/)
[![Base](https://img.shields.io/badge/base-KaizPatchX%201.10.4-blue)](https://github.com/Kai-Z-JP/KaizPatchX)

[KaizPatchX](https://github.com/Kai-Z-JP/KaizPatchX)（RealTrainMod 1.7.10 の非公式改造版）を土台にした**軽量化フォーク**です。

狙いは「列車がたくさん走るマルチサーバー」です。6 両編成が 30〜50 本走り、50〜100 人が乗っていても、サーバーの TPS を保てるようにしています。あわせて、クライアントの起動の遅さ（モデルパックの読み込み）と、列車の見た目の乱れも直しています。

ゲームの遊び方や機能は KaizPatchX と同じです。KaizPatchX 本来の説明は [docs/KaizPatchX/README.md](docs/KaizPatchX/README.md) にあります。

> **注意**: このフォークの使用で起きたことに責任は持てません。入れる前に必ずワールドのバックアップを取ってください。

---

## KaizPatchX 1.10.4 との違い

### サーバーの負荷を減らす

| 変えたところ | 元の動き | このフォーク |
|---|---|---|
| 台車がレール上の位置を探す計算 | 毎 tick、レールの全点を調べる | 範囲を絞って探す（結果は同じ） |
| 列車の位置パケット | 全員に送る | その列車が見えている人だけに、動いたときだけ送る（100 tick に 1 回は必ず送る） |
| 座席などの車両部品 | 部品ごとに移動パケットを送り、毎 tick 位置と水・溶岩を判定する | 部品のパケットは送らない。車両が止まっている tick は計算しない |
| チャンクローダー | 毎回 Forge に読み込みを頼み直す | 範囲が変わったときだけ頼む |
| 何もしない装置（レールの土台・TileEntityEffect・モデル名が入った架線柱） | 毎 tick 巡回する | 巡回から外す |
| エンティティの追跡 | 見ている人がいなくても照合する | 見ている人がいなければ照合しない。照合は目印ビットで速くする |
| 信号機 | 書き換えのたびに周りの全員へ送る | 前の tick と状態が違うときだけ送る |
| 列車のデータ（NBT） | 追跡が始まるたびに全員へ送る | 見始めた人だけに送る（取りこぼしに備えて 10 tick 後と 40 tick 後に送り直す） |
| DataMap | 同じ値でも送る | 同じ値なら送らない |
| ログイン時の保護データ | 誰か入るたびに全件を全員へ送る | 入った本人だけに送る |
| スクリプトに無い関数を呼んだときのエラー | 毎回ログに出す | 1 回だけ出す |

### 列車の見た目を直す

- **連結面のめり込み・ガクガク**：元は車両ごとに位置を送る tick がずれていたため、TPS が 20 を切ると隣どうしの車両が食い込んだり離れたりしていました。同じ編成の車両と台車は、同じ tick に位置を送るようにしました。
- **編成ごと一瞬止まって見える**：TPS が低いときは、次の送信まで待つと間が空きすぎる場合に早めに送ります。
- **列車が遠くで消える**：設定 `VehicleRenderDistance`（既定 1024 ブロック、0 でバニラと同じ）を足しました。バニラは約 140 ブロックで消えます。サーバー側の view-distance や entity-tracking-range も合わせて広げてください。

### 元からあった不具合の修正

- 編成の所属チャンクがずれたまま保存され、Mohist などの Cauldron 系サーバーが再起動時に車両を消してしまう。
- 車両を読み込むたびに、同じ位置の座席が増えていく。
- 同じミリ秒に編成ができると編成 ID が重なり、保存後に別の編成と混ざる。
- モデルパックの並列読み込み中にクラスローダーの設定が壊れ、`NoClassDefFoundError`（PropertyMap）でサーバーが落ちることがある。
- ログイン中（ワールドを受け取る前）に届いた音・大型レール・電線のパケットでエラーになり、接続を切られる。

### クライアントの起動を速くする

- パックの SHA-1 を覚えておく（`fixrtm-cache/pack-digests.txt`）。フォルダー形式のパックは、使うときまで計算しない。
- zip の中の名前一覧を覚えておく（`fixrtm-cache/zip-listing.bin`）。1 ファイル読むたびに zip を 1 周しない。
- パックの zip を並列で開く。mods 以下のファイル一覧を使い回す。サウンド用 zip の名前一覧も使い回す。
- スクリプトのクラス探し・Nashorn の Context・コンパイル結果を使い回す。
- モデルの読み込みスレッドを増やす（コア数 ÷ 3 → コア数 − 2）。
- Java 8u51（公式ランチャー同梱）の Nashorn は複数スレッドで同時に動かすと固まるので、その Java のときはスクリプトを 1 本ずつ実行する。新しい Java 8（Zulu 8u492 などで確認）では並列で動かす。

### クライアントの描画

- 信号機は、見た目が変わったときだけ描き直す。
- 地形を描き直すたびに装置一覧を全部調べていた処理（`RenderGlobal` の `removeAll`）を、消すものがないときは飛ばす。

---

## 測った結果

条件によって大きく変わるので、目安として見てください。

| 条件 | KaizPatchX 1.10.4 | このフォーク |
|---|---|---|
| 平坦なワールド、6 両 × 30 編成、ダミー 50 人、90 km/h | 1 tick 約 28 ms、パケット 12,478 個/tick | 1 tick 約 18 ms、1,720 個/tick |
| 連結面のずれ（TPS 17.7 のとき、計算） | ±1.28 m | ±0.05 m |
| 編成が止まって見える tick（TPS 15.6） | 21% | 1.1% |
| クライアントの起動〜モデルパック読み込み完了（大きな mods 構成、Zulu 8） | 約 157 秒 | 約 66 秒 |

実際の大規模マップでは、RTM 以外（他 MOD・サーバー本体・モデルパックのスクリプト）の重さも大きく効きます。

---

## 入れ方

1. ワールドとサーバー一式のバックアップを取る。
2. サーバーとクライアントの mods から KaizPatchX の jar を外し、このフォークの jar を入れる。
3. 起動する。

MOD の版番号は KaizPatchX と同じ 1.10.4 のままです。

## 切り替えスイッチ

どれも既定で**有効**です。問題が出たときに、JVM 引数で元の動きに戻せます（例: `-Dkaizpatch.signalUpdateOnlyOnChange=false`）。

| スイッチ | 内容 | 効く側 |
|---|---|---|
| `kaizpatch.signalUpdateOnlyOnChange` | 信号機は変わったときだけ知らせる・描き直す | 両方 |
| `kaizpatch.trainNbtToWatcherOnly` | 列車の NBT は見始めた人だけへ送る | サーバー |
| `kaizpatch.dataMapSkipSame` | DataMap の同じ値は送らない | 両方 |
| `kaizpatch.packDigestCache` | パックの SHA-1 を覚える | クライアント |
| `kaizpatch.zipListingCache` | zip の名前一覧を覚える | クライアント |
| `kaizpatch.parallelPackOpen` | パックの zip を並列で開く | クライアント |
| `kaizpatch.archiveIndex` | zip ごとの名前→パスの索引 | クライアント |
| `kaizpatch.fileListingCache` | mods 以下の一覧を使い回す | クライアント |
| `kaizpatch.soundZipIndex` | サウンド用 zip の名前一覧 | クライアント |
| `kaizpatch.scriptClassCache` | スクリプトのクラス探しの結果を覚える | 両方 |
| `kaizpatch.compiledScriptCache` | コンパイル済みスクリプトを使い回す | 両方 |
| `kaizpatch.sharedScriptContext` | Nashorn の Context を共有する | クライアント |
| `kaizpatch.fastTileEntityList` | 装置一覧の removeAll を軽くする | クライアント |

---

## ビルド

Java 8 が必要です（Zulu 8 で確認）。

```sh
./gradlew build
```

`build/libs/` に jar ができます。

### 負荷試験用 MOD（任意）

`src/bench` は、サーバーにだけ入れる負荷試験用の別 MOD です。本体の jar には入りません。

```sh
./gradlew loadTestJar reobf
```

`build/libs/rtm-loadtest-0.1.jar` ができます。サーバーのコンソールか OP で `/rtmlt` を使います。

- ダミープレイヤーの追加・着席
- 試験列車の配置・走行（ノッチ運転、駅停車、前の列車との間隔の確保）
- tick 時間の計測・記録（`rtmloadtest-results.txt`）
- パケット数・ブロック更新の集計
- 連結面の車間の記録

---

## クレジット・ライセンス

- **RealTrainMod / NGTLib / MCTE**：ngt5479 氏
- **KaizPatchX**：Kai-Z-JP 氏と貢献者のみなさん（fixRTM 由来のコードを含む）
- このフォークは、原作者の許可を得て公開しています。

ライセンスは KaizPatchX と同じです（[LICENCE](LICENCE)、[LICENSE-FOR-ORIGINAL-AUTHOR.txt](LICENSE-FOR-ORIGINAL-AUTHOR.txt)）。元の NGTLib / RTM / MCTE 以外の差分は、例外付きの GNU LGPL v3 です。
