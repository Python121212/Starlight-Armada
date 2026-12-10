# Starlight Armada

[![Build](https://github.com/Python121212/Starlight-Armada/actions/workflows/build.yml/badge.svg)](https://github.com/Python121212/Starlight-Armada/actions/workflows/build.yml)

星の光をテーマにした **Minecraft Forge Mod（1.20.1 / Forge 47.x）** です。  
A starlight-themed Minecraft Forge mod for Minecraft 1.20.1.

## 概要 / Features

| コンテンツ | 説明 |
| --- | --- |
| ⭐ 星光の欠片 (Starlight Shard) | 基本素材アイテム |
| ⛏️ 星光鉱 (Starlight Ore) | やや光る鉱石。採掘で星光の欠片をドロップ（シルクタッチ対応） |
| 🧱 星光ブロック (Starlight Block) | 9つの欠片から合成できる光るブロック |
| 🎨 クリエイティブタブ | 「スターライト・アーマダ」専用タブ |
| 🌏 多言語対応 | 日本語 / 英語 |

## 必要環境 / Requirements

- **JDK 17**（Minecraft 1.20.1 と同じ）
- Gradle はリポジトリに同梱の **Gradle Wrapper (8.8)** を使用（別途インストール不要）

## ビルド方法 / Building

```bash
./gradlew build
```

成果物: `build/libs/starlightarmada-0.1.0.jar` を `mods/` フォルダへ。

### 開発用ランチ / Dev runs

```bash
./gradlew runClient   # クライアント起動
./gradlew runServer   # サーバー起動
```

## GitHub Actions / CI・CD

このリポジトリでは GitHub Actions と GitHub CLI を使って自動ビルドしています。

- **push / PR のたびに** JDK 17 でビルドを実行し、JAR を Actions のアーティファクトとしてアップロード
  - [Actions タブ](https://github.com/Python121212/Starlight-Armada/actions) → ワークフロー実行 → **Artifacts** から JAR をダウンロード
- **`v*` タグを push すると** GitHub Release を自動作成し、JAR を添付

```bash
# リリースの例
git tag v0.1.0
git push origin v0.1.0
```

## プロジェクト構成 / Project layout

```
├── src/main/java/com/starlightarmada/   # Mod本体（Java 17）
│   ├── StarlightArmada.java             # エントリポイント
│   └── registry/                        # アイテム・ブロック・タブの登録
├── src/main/resources/
│   ├── META-INF/mods.toml               # Modメタデータ
│   ├── assets/starlightarmada/          # モデル・テクスチャ・言語ファイル
│   └── data/starlightarmada/            # レシピ・ドロップ（ロットテーブル）
├── tools/generate_textures.py           # ピクセルテクスチャ生成スクリプト
└── .github/workflows/build.yml          # CI（ビルド＆リリース）
```

## テクスチャの再生成 / Regenerating textures

```bash
pip install pillow
python3 tools/generate_textures.py
```

## ライセンス / License

[MIT](LICENSE)

---

*This is an unofficial Minecraft mod and is not affiliated with Mojang or Microsoft.*
