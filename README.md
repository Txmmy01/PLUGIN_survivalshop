# ShopSell

Minecraft Paper plugin for configurable buying and selling with Vault economy.

## Requirements
- Paper 26.4.1
- Java 25
- Vault + an economy provider (for example EssentialsX)

## Build
```bash
mvn -B clean verify
```
The plugin JAR is created at `target/ShopSell-1.0.0.jar`. GitHub Actions runs the same build on pushes and pull requests and uploads the JAR as an artifact.

## Commands
- `/shop` — open the shop
- `/sell` — open the sell menu
- `/chest-give` — give a protected shop token
- `/shopsell reload` — reload all YAML files

See the generated configuration files in `src/main/resources`.

## Installation
1. Install Paper 26.4.1 with Java 25.
2. Install Vault and an economy provider.
3. Copy `ShopSell-1.0.0.jar` into the server's `plugins` directory.
4. Start the server once, edit `plugins/ShopSell/*.yml`, then run `/shopsell reload`.
