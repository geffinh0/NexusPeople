# Identidade visual

Jardim botânico noturno com precisão técnica. A planta sempre diz algo sobre o conteúdo; onde não diz, não entra.

## Cores e letras

Definidas como variáveis em `frontend/src/styles.css`, com tema escuro (padrão) e claro. Verde é ação e estado bom; champanhe é foco e contagem; âmbar e vermelho mantêm o sentido de atenção e erro, sempre com texto junto. As séries dos gráficos são verde e lilás porque continuam distintas no daltonismo.

- Instrument Serif: títulos e números de destaque.
- Manrope: interface.
- IBM Plex Mono: contagens e atalhos.

## Plantas e dados

| Onde | O que mostra |
|---|---|
| Visão geral | Um ramo por departamento e uma folha por pessoa (ou o grupo que a legenda disser). Folha dourada: admissão no período. Clicar abre a lista. |
| Integrações | Uma faixa por fonte até o cadastro, mais larga quanto mais pessoas traz. Só a fonte em dia corre; pausada, vazia ou desatualizada fica tracejada. |
| Entrada | Estufa à noite, sem dado. |

Dado é desenho vetorial, com número ao lado e link por teclado. Planta realista é imagem pronta, nunca 3D ao vivo: o navegador não chega à mesma qualidade e pesa em computador simples. As cenas estão em `tools/imagens` e se refazem com o Blender.

## Movimento

De 0,16 a 0,8 segundo, para mostrar de onde algo veio ou o que mudou. Não atrasa clique, tabela nem formulário. Tudo para com a preferência do sistema ou com "Menos movimento" no menu.

## Material de terceiros

- Modelos `calathea_orbifolia_01`, `anthurium_botany_01`, `fern_02` e `pachira_aquatica_01`: Poly Haven, domínio público (CC0). Luz, estufa e orvalho são nossos.
- Instrument Serif, Manrope e IBM Plex Mono: SIL Open Font License, servidas pela própria plataforma.
- Motion: MIT. Lucide: ISC.
