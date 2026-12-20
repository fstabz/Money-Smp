# MoneySMP (Paper 1.21.11)

Team-based Money SMP style event plugin. Needs Paper 1.21.11 and Java 21.

## Get the jar (pick one)

### A) No install: let GitHub build it
1. Make a free GitHub account and create a new repository.
2. Upload everything in this folder (keep the `.github` folder).
3. Open the repo's "Actions" tab, wait for "Build plugin" to go green.
4. Open that run and download the `MoneySMP-jar` artifact. Unzip it to get `MoneySMP-1.0.0.jar`.

### B) Build on your own PC
1. Install JDK 21 and Maven.
2. In this folder run: `mvn package`
3. Your jar is `target/MoneySMP-1.0.0.jar`.

## Install on the server
1. Stop the server.
2. Put `MoneySMP-1.0.0.jar` in the server's `plugins` folder.
3. Start the server. `plugins/MoneySMP/config.yml` is created on first run.

## Setting up an event
```
/msmp team create Red &c
/msmp team add Red PlayerName
/msmp setbase Red          (stand at the team's base)
/msmp start                (starts the event, default 5 days)
/standings                 (team scores)
/msmp stop                 (ends it and announces the winner)
```
Admin commands need the `moneysmp.admin` permission (ops have it by default).
