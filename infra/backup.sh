#!/bin/sh
# Copia o banco inteiro para um arquivo e apaga as cópias antigas. Rode na raiz do projeto, por exemplo pelo cron:
#   0 3 * * * cd /caminho/NexusPeople && sh infra/backup.sh /caminho/copias 30
set -eu
umask 077 # a cópia contém dados pessoais
dir=${1:?informe a pasta das cópias}
days=${2:-30}
case $days in ''|*[!0-9]*) echo "Dias de guarda inválidos: $days" >&2; exit 1;; esac
mkdir -p "$dir"
file="$dir/nexus-$(date +%Y%m%d-%H%M%S).dump"
trap 'rm -f "$file.parcial"' EXIT
# O usuário administrador lê todas as empresas; os papéis da aplicação são limitados por RLS.
docker compose exec -T db pg_dump -U postgres -Fc nexus > "$file.parcial"
docker compose exec -T db pg_restore --list < "$file.parcial" > /dev/null # só vale se puder ser lida de volta
mv "$file.parcial" "$file"
# Só depois de uma cópia boa as antigas saem.
find "$dir" -maxdepth 1 -name 'nexus-*.dump' -mtime +"$days" -delete
echo "$file"
