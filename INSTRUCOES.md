# Monitor de Bateria v2 — experimental
Aplicativo offline para consultar e arquivar o histórico de bateria. A interface tem navegação diária por deslize, calendário e visões semanal/mensal. O dia começa às 05h locais. A coleta é tentada ao abrir e diariamente, sem serviço permanente.

## Instalação
Em Actions, abra a execução bem-sucedida de Compilar APK v2 e baixe o artefato. Extraia o APK e instale.

## Permissões de diagnóstico
Com ADB autorizado, execute:
```
adb shell pm grant br.com.rimonier.monitorbateria android.permission.DUMP
adb shell pm grant br.com.rimonier.monitorbateria android.permission.PACKAGE_USAGE_STATS
```
Abra o app e toque Atualizar. Autorize alarmes exatos nas configurações se disponíveis. A coleta pode ser impedida pelo HyperOS ou pelo encerramento forçado. As permissões não garantem que o processo consiga executar dumpsys; a tela indica se a recuperação falhar. Não é necessário root.

## Limitações desta versão
O parser do histórico nativo ainda precisa ser validado no POCO X8 Pro. O gráfico não interpola lacunas superiores a seis horas. Consumo e carga são somas das variações observadas, não medições em mAh. Tempo de tela é parcial; estimativa restante e tempo ativo ainda não implementados. CSV é compartilhado como texto. PNG e JSON exportáveis, alarmes configuráveis e agregações estatísticas completas são pendentes. Não há upload de dados.

## Diagnóstico
```
adb shell run-as br.com.rimonier.monitorbateria cat files/diagnostic.txt
```
O diagnóstico pode conter nomes de aplicativos e eventos privados; revise antes de compartilhar.
