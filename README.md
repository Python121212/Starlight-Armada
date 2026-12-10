# Starlight Armada

[![Build](https://github.com/Python121212/Starlight-Armada/actions/workflows/build.yml/badge.svg)](https://github.com/Python121212/Starlight-Armada/actions/workflows/build.yml)

Minecraft **1.20.1 / Forge 47.x** 向けModプロジェクトの雛形（スケルトン）です。  
ゲームコンテンツはまだ入っていません — この構成のまま自由に開発を始められます。

A clean starter skeleton for a Minecraft Forge 1.20.1 mod, with GitHub Actions CI/CD.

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

## コンテンツの追加 / Adding content

- **アイテム**: `src/main/java/com/starlightarmada/registry/ModItems.java` に登録例を記載
- **ブロック**: `src/main/java/com/starlightarmada/registry/ModBlocks.java` に登録例を記載
- モデル・テクスチャ・言語ファイルは `src/main/resources/assets/starlightarmada/` へ
- レシピ・ドロップ等は `src/main/resources/data/starlightarmada/` へ

## GitHub Actions / CI・CD

- **push / PR のたびに** JDK 17 でビルドを実行し、JAR を Actions のアーティファクトとしてアップロード
- Gradle Wrapper の検証（supply-chain 対策）
- **`v*` タグを push すると** GitHub Release を自動作成し、JAR を添付（gh CLI 使用）

```bash
# リリースの例
git tag v0.1.0
git push origin v0.1.0
```

→ [Releases](https://github.com/Python121212/Starlight-Armada/releases) から JAR をダウンロードできます。

## プロジェクト構成 / Project layout

```
├── src/main/java/com/starlightarmada/   # Mod本体（Java 17）
│   ├── StarlightArmada.java             # エントリポイント
│   └── registry/                        # アイテム・ブロック登録の枠組み
├── src/main/resources/
│   ├── META-INF/mods.toml               # Modメタデータ
│   ├── assets/starlightarmada/          # モデル・テクスチャ・言語ファイル（要作成）
│   └── data/starlightarmada/            # レシピ・ドロップ等（要作成）
└── .github/workflows/build.yml          # CI（ビルド＆リリース）
```

## ライセンス / License

[MIT](LICENSE)

---

*This is an unofficial Minecraft mod and is not affiliated with Mojang or Microsoft.*
