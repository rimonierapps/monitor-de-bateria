# Monitor de Bateria v3

Aplicativo offline (sem internet, sem envio de dados) para acompanhar a bateria do Poco X8 Pro ao longo do tempo.
O dia começa às 05h por padrão (configurável em Config.).

## Instalação
O APK chega pelo Telegram (rimonier_bot) a cada compilação, e também fica em Releases e no artefato do Actions.
A chave de assinatura é fixa: a V3 instala por cima da V2 sem perder registros.
(A V2 foi a última que exigiu desinstalar a anterior.)

## Permissões
- **Histórico nativo** (recupera os dias anteriores): no PC, com depuração USB autorizada:
  `adb shell pm grant br.com.rimonier.monitorbateria android.permission.DUMP`
- **Acesso de uso** (tela e tempo por app): botão Permissões > Abrir acesso de uso.
- **Notificações**: pedidas ao ativar um alarme em Config.
- No HyperOS, libere o app em Início automático e deixe a economia de bateria dele em Sem restrições.

## Como os dados são coletados
- **Histórico nativo**: `dumpsys batterystats --history`, importado ao abrir o app, às 05h e a cada ~12 h.
- **Coleta própria**: um registro a cada ~15 min (o Android pode atrasar em Doze), com horário real, nível, carga, tela, modo e versão do sistema.
- **Acesso de uso**: eventos de tela dos últimos dias, quando a permissão está concedida.
- Os registros são **permanentes** (arquivos de texto só de acréscimo). Nada é descartado.
- A origem de cada dado é guardada (sistema, app) e aparece no gráfico: verde = sistema, azul = app, faixa vermelha = sem dados. Nada é interpolado.

## Métricas
Consumo (pontos), consumo médio em pontos por hora, cobertura e lacunas, tela ligada, tempo ativo (CPU desperta),
modos de energia, restante estimado com confiabilidade, tempo em primeiro plano por app (não é mAh),
comparativo por versão do sistema e modo, evolução semanal.

## Exportar
CSV, JSON e PNG são salvos em Downloads/MonitorBateria (PNG em Imagens/MonitorBateria) e podem ser compartilhados.
"Diagnóstico do sistema" salva um arquivo com o resultado da leitura do histórico para depuração.

## Limites conhecidos
- O Android não informa Ultimate e Balanceado: escolha o modo manualmente em Config. (a economia padrão é detectada).
- Consumo por app em mAh não é acessível sem root; é mostrado o tempo em primeiro plano.
- Métricas proprietárias da Xiaomi podem não existir no BatteryStats.
- Alarmes são verificados a cada ~15 min, não no instante exato.
