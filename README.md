# Semáforo Corridas (Uber & 99)

Aplicativo Android nativo (Kotlin + Jetpack Compose + Material 3) 100% offline e de baixíssimo consumo de bateria para analisar ofertas de corrida da **Uber** e da **99** em tempo real.

## Como compilar o APK sem instalar o Android Studio (GitHub Actions)

1. Crie um repositório (pode ser **privado**) no GitHub.
2. Extraia este ZIP e envie todos os arquivos para a raiz do repositório (garantindo que `.github/workflows/build-apk.yml` esteja incluído).
3. No GitHub, abra a aba **Actions** → selecione **Build & Test Android APK** → clique em **Run workflow** (ou aguarde o disparo automático do push).
4. Ao finalizar (cerca de 3–5 minutos), baixe o artefato **`SemaforoCorridas-debug-apk`** ou **`SemaforoCorridas-release-apk`** na seção **Artifacts**.

## Como instalar no Android 13, 14 ou 15 (Sideload + Acessibilidade)

1. Transfira o arquivo `.apk` para o celular e instale-o (autorize "Instalar apps desconhecidos" no gerenciador de arquivos).
2. **Antes de ligar a Acessibilidade (obrigatório no Android 13+):**
   - Vá em **Configurações → Aplicativos → Semáforo Corridas**.
   - Toque no menu **⋮** (três pontinhos no canto superior direito) e selecione **Permitir configurações restritas** (confirme com sua senha/biometria).
3. Abra o **Semáforo Corridas**:
   - Toque em **Ativar** em *Overlay Flutuante* e libere "Sobrepor a outros apps".
   - Toque em **Configurar** em *Serviço de Acessibilidade* → **Apps instalados** → **Semáforo Corridas** → Ative.
4. Use o **Simulador de Teste** dentro do próprio app para calibrar seus custos e confirmar que o semáforo flutuante aparece corretamente.
