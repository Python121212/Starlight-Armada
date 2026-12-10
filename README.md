# Starlight Armada

[![Build](https://github.com/Python121212/Starlight-Armada/actions/workflows/build.yml/badge.svg)](https://github.com/Python121212/Starlight-Armada/actions/workflows/build.yml)

Minecraft **1.20.1 / Forge 47.x** 向けMod。船や宇宙戦艦を建造して宇宙へ飛び立ち、マルチプレイで戦うことが最終目標です。  
A starlight-themed Minecraft Forge mod for 1.20.1 — long-term goal: physics ships, seamless space travel, multiplayer planetary battles.

## 現在の機能 / Current features

### 🔧 Physics Assembler（物理アセンブラ）

ブロックを**物理演算オブジェクト**に変換するコアアイテムです（[Create Aeronautics の Physics Assembler](https://www.youtube.com/watch?v=PHzuKFBk9SA) を参考にした機能設計）。

| 操作 | 動作 |
| --- | --- |
| ブロックに**右クリック** | そのブロックが**物理ボディ化**（重力で落下・攻撃で押せる） |
| 物理ボディに隣接するブロックを右クリック | そのブロックが**合体**し、1つのオブジェクトとして振る舞う（ブロックを橋渡しすれば物理ボディ同士も統合） |
| 物理ボディを**右クリック**（アセンブラ所持中） | 通常ブロックへ**復元**（グリッドに自動整列。空間がふさがっていると失敗） |

- **物理演算**: 重力 / 空気抵抗 / 水の浮力（木・羊毛は浮き、石・鉄は沈む）/ 衝突・反発 / **回転（トルク・角速度・慣性モーメント）** / **素材別摩擦**（氷は滑り、ソウルサンドは粘着）/ 静止摩擦 / **連打でゴロゴロ転がる打撃**（飛ばさない・重いブロックほど動かない）

#### ブロック特性（Create Aeronautics / Sable 公式分類に準拠）

| 分類 | 質量 | 例 |
|---|---|---|
| super_light | 0.25 | 羊毛・葉・木製階段/スラブ・フェンス・ドア・カーペット・板ガラス・梯子・提灯・雪・竹 |
| light | 0.5 | 板・原木・樽・チェスト・作業台 |
| normal | 1.0 | 土・砂・ガラス・銅ブロック・スライム・骨ブロック |
| heavy | 2.0 | 石・丸石・深層石・黒石・玄武岩・黒曜石 |
| super_heavy | 4.0 | 鉄・金・金剛石・エメラルド等の貯蔵ブロック・金床 |
| absurdity | 1000 | 岩盤 |

摩擦: 氷=0.0 / 石=0.05（砥石）/ 泥=0.25 / 標準=1.0 / ソウルサンド・ハニー・サボテン=1.65（粘着）　反発: スライムブロック=0.5

データパックで自由に上書き可能（`data/<名前空間>/physics_properties/*.json`）:

```json
{
  "selector": "minecraft:ice",
  "priority": 100,
  "mass": 0.9,
  "friction": 0.02,
  "restitution": 0.2
}
```

#### 🛠 デバッグコマンド（バグ調査用・チートON必要）

`/starlightarmada …`（省略形 `/sarm …`）:

| コマンド | 動作 |
|---|---|
| `info` | 16ブロック以内の物理ボディの状態表示（質量・速度・回転） |
| `freeze` | 最寄りの物理ボディの動きを停止（暴走停止） |
| `reset` | 最寄りの物理ボディを正対に戻して停止（回転バグ修復） |
| `remove` | 最寄りの物理ボディを削除（ゴースト修復） |
| `restore` | 強制分解（ブロック復元・空間がふさがっていても実行） |
| `props <mass\|friction\|restitution> <ブロックID\|#タグ> <値>` | その場で特性上書き（動作調整用） |
| `clearprops` | 実行時上書きを全消去 |
| `reload` | データパックの物理プロパティJSONを再読み込み |
- **クリエイティブタブ**: 「スターライト・アーマダ」

## 必要環境 / Requirements

- **JDK 17**
- Gradle は同梱の **Gradle Wrapper (8.8)** を使用

## ビルド方法 / Building

```bash
./gradlew build       # 成果物: build/libs/starlightarmada-0.2.0.jar
./gradlew runClient   # クライアント起動
```

## GitHub Actions / CI・CD

- push / PR ごとにビルド → JAR をアーティファクトとしてアップロード
- Gradle Wrapper の検証（supply-chain 対策）
- `v*` タグの push で **GitHub Release を自動作成**（JAR 添付、gh CLI 使用）

## ロードマップ / Roadmap

1. ✅ **M1**: Physics Assembler + 物理ボディ（本実装）
2. ⬜ **M2**: 船の建造（船体へのブロック組み込み・乗り物化）
3. ⬜ **M3**: 地表 → 宇宙のシームレス境界（高度演出・重力変化）
4. ⬜ **M4**: 宇宙航行 + 惑星システム（LOD天体・着陸・4惑星スポーン分散）
5. ⬜ **M5**: マルチ同期検証（4人サーバー）
6. ⬜ **M6**: 戦闘（艦砲・奇襲・惑星破壊）

## プロジェクト構成 / Project layout

```
├── src/main/java/com/starlightarmada/
│   ├── StarlightArmada.java        # エントリポイント
│   ├── entity/PhysicsBodyEntity.java   # 物理ボディ（重力・浮力・衝突・打撃）
│   ├── item/PhysicsAssemblerItem.java  # 物理アセンブラ
│   ├── physics/                    # ボディデータ・質量計算
│   ├── registry/                   # アイテム・エンティティ・タブ登録
│   └── client/                     # クライアント描画（専用サーバーでは非読込）
├── src/main/resources/
│   ├── META-INF/mods.toml
│   ├── assets/starlightarmada/     # モデル・テクスチャ・言語
└── .github/workflows/build.yml     # CI（ビルド＆リリース）
```

## 謝辞 / Credits

- Physics Assembler の機能設計の参考: [Create Aeronautics](https://modrinth.com/mod/create-aeronautics)（解説動画: [めねず / Menezu 氏](https://www.youtube.com/watch?v=PHzuKFBk9SA)）
- 物理ボディ設計のコンセプト参考: [Sable](https://github.com/ryanhcode/sable) by ryanhcode（※ 本実装は Sable のコードを含まない独立実装です。Sable は PolyForm Shield License のため、コードの再利用は行っていません）

## ライセンス / License

[MIT](LICENSE)

---

*This is an unofficial Minecraft mod and is not affiliated with Mojang or Microsoft.*
