# Identidade visual

Jardim botânico noturno com precisão técnica. A planta sempre diz algo sobre o conteúdo; onde não diz, não entra.

## Cores e letras

Definidas como variáveis em `frontend/src/styles.css`, com tema escuro (padrão) e claro. Verde é ação e estado bom; champanhe é foco e contagem; âmbar e vermelho mantêm o sentido de atenção e erro, sempre com texto junto. As séries dos gráficos são verde e lilás porque continuam distintas no daltonismo.

- Instrument Serif: títulos e números de destaque.
- Manrope: interface.
- IBM Plex Mono: contagens e atalhos.

## Cenas 3D

| Onde | O que mostra |
|---|---|
| Visão geral | Cada galho é um departamento; cada folha, uma pessoa (ou o número que a legenda disser). Folha clara: admissão no período. Clicar abre a lista. |
| Integrações | Cada bulbo é uma fonte, ligada ao cadastro por uma raiz mais grossa quanto mais pessoas traz. Só fonte em dia tem fluxo. |
| Entrada | Jardim, sem dado. |

Regras: um arquivo por cena em `src/scene/`, carregado só quando aparece; para de desenhar quando nada muda ou sai da tela; se o computador não acompanha, vira imagem parada; as legendas são links comuns, por teclado e leitor de tela; sem placa de vídeo, fica a lista.

## Movimento

De 0,16 a 0,8 segundo, para mostrar de onde algo veio ou o que mudou. Não atrasa clique, tabela nem formulário. Tudo para com a preferência do sistema ou com "Menos movimento" no menu.

## Material de terceiros

- Samambaia (`fern_02`), calathea (`calathea_orbifolia_01`) e casca (`bark_willow`): Poly Haven, domínio público (CC0), reduzidos para a web em `frontend/public/3d`.
- Instrument Serif, Manrope e IBM Plex Mono: SIL Open Font License, servidas pela própria plataforma.
- three.js e Motion: MIT. Lucide: ISC.
