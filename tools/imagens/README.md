# Imagens de planta

Cenas do Blender que geram `frontend/public/imagens`. Só são necessárias para mudar as imagens; a plataforma não usa nada daqui. Precisa de Python 3.13 e uns 4 GB de memória; cada render final leva alguns minutos.

```bash
python3.13 -m venv v && v/bin/pip install bpy==5.3.1 pillow
v/bin/python baixar.py a 2k fern_02 calathea_orbifolia_01 anthurium_botany_01 pachira_aquatica_01 shrub_sorrel_01 nettle_plant
v/bin/python entrada.py prova          # rascunho, cerca de um minuto
v/bin/python entrada.py alta fundo     # estufa.webp
v/bin/python entrada.py alta larga     # estufa-larga.webp, da Visão geral
v/bin/python entrada.py alta frente    # folhas.webp, com fundo transparente
```

Depois, converta os PNG para WebP com o Pillow. Os modelos são do Poly Haven, em domínio público (CC0).
