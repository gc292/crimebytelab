#!/usr/bin/env bash
# End-to-end test on this machine, without VMs: starts the four servers and PostgreSQL (infra/scripts/run-local.sh
# --serve), then drives the Employee CLI as bob (manager) and charlie (examiner).
# Needs `make pki`, `mvn package` and the PostgreSQL server programs (PGBIN names their folder).
# Each run uses new case numbers, so it can be repeated against the same database.
set -uo pipefail
export LC_ALL=${LC_ALL:-en_US.UTF-8} # PostgreSQL on macOS refuses to start without a valid locale
cd -- "$(dirname -- "$0")/.." || exit
root=$PWD
logs=$root/target/local
work=$(mktemp -d)
BOB=22222222-2222-4222-8222-222222222222
CHARLIE=33333333-3333-4333-8333-333333333333
pass=0
fail=0

# Prefer an explicit PostgreSQL directory, then PATH, then installed versions.
pgbin=${PGBIN:-}
if [[ -z $pgbin ]]; then
    pg_ctl_path=$(command -v pg_ctl || true)
    if [[ -z $pg_ctl_path ]]; then
        for candidate in /opt/homebrew/opt/postgresql@*/bin/pg_ctl /usr/lib/postgresql/*/bin/pg_ctl; do
            [[ ! -x $candidate ]] || pg_ctl_path=$candidate
        done
    fi
    pgbin=$(dirname -- "${pg_ctl_path:-.}")
fi
db_port=${DB_PORT:-5433}
psql_() { "$pgbin/psql" -XtA -h 127.0.0.1 -p "$db_port" -U postgres -d cases -c "$1"; }

mkdir -p "$logs"
: >"$logs/serve.out"
LOGIN_ATTEMPTS_PER_MINUTE=1000 bash infra/scripts/run-local.sh --serve >"$logs/serve.out" 2>&1 &
stack=$!
cleanup() {
    kill "$stack" 2>/dev/null
    wait "$stack" 2>/dev/null
    rm -rf "$work"
}
trap cleanup EXIT
for _ in $(seq 150); do
    grep -q STACK-READY "$logs/serve.out" && break
    kill -0 "$stack" 2>/dev/null || break
    sleep 0.5
done
grep -q STACK-READY "$logs/serve.out" || {
    echo "the stack did not start:"
    cat "$logs/serve.out"
    exit 1
}

# cli <user> <commands and answers, one per line>: runs the CLI, prints what it answered
cli() {
    local user=$1
    shift
    (
        printf 'login\n%s\ntest\n' "$user"
        printf '%s\n' "$@"
        printf 'exit\n'
    ) | (
        set -a
        # The generated environment file is available only after make pki.
        # shellcheck source=/dev/null
        . "$root/pki/vms/employee/keystore.env"
        set +a
        env TLS_DIR="$root/pki/vms/employee" \
            SERVER_URL=https://localhost:9443 \
            SIGNING_DIR="$root/pki/employees" \
            sh "$root/apps/employee-cli/target/appassembler/bin/employee-cli" 2>&1
    )
}
check() { # check <name> <output> <expected text>
    if grep -qF -- "$3" <<<"$2"; then
        pass=$((pass + 1))
        printf '  ok    %s\n' "$1"
    else
        fail=$((fail + 1))
        printf '  FAIL  %s\n        wanted: %s\n        got:    %s\n' "$1" "$3" "$(tail -c 300 <<<"$2")"
    fi
}
refute() { # refute <name> <output> <text that must not appear>
    if grep -qF -- "$3" <<<"$2"; then
        fail=$((fail + 1))
        printf '  FAIL  %s (found: %s)\n' "$1" "$3"
    else
        pass=$((pass + 1))
        printf '  ok    %s\n' "$1"
    fi
}
equals() { if [[ $2 == "$3" ]]; then
    pass=$((pass + 1))
    printf '  ok    %s\n' "$1"
else
    fail=$((fail + 1))
    printf '  FAIL  %s (%s, wanted %s)\n' "$1" "$2" "$3"
fi; }

head -c 1500000 /dev/urandom >"$work/evidence.bin"

echo "== login"
check "bob logs in as a manager" "$(cli bob)" '"role":"manager"'
check "a wrong password is refused" "$( (printf 'login\nbob\nwrong\nexit\n') | (
    set -a
    # The generated environment file is available only after make pki.
    # shellcheck source=/dev/null
    . "$root/pki/vms/employee/keystore.env"
    set +a
    env TLS_DIR="$root/pki/vms/employee" \
        SERVER_URL=https://localhost:9443 \
        SIGNING_DIR="$root/pki/employees" \
        sh "$root/apps/employee-cli/target/appassembler/bin/employee-cli" 2>&1
))" '401'

echo "== help shows only what the role can do"
check "a manager sees the manager commands" "$(cli bob help)" 'revoke-certificate'
out=$(cli charlie help)
check "an examiner sees the evidence commands" "$out" 'upload-evidence'
refute "an examiner does not see the manager commands" "$out" 'Managers only'

echo "== upload (signed) and download (signed)"
out=$(cli bob create-case "Integration test" "tests")
CASE=$(grep -o '"caseId":"[^"]*"' <<<"$out" | head -1 | cut -d'"' -f4)
check "the server issues the case number" "$CASE" "CBL-$(date +%Y)-"
out2=$(cli bob create-case "Integration test 2" "tests")
equals "two cases never get the same number" "$([[ $CASE != "$(grep -o '"caseId":"[^"]*"' <<<"$out2" | head -1 | cut -d'"' -f4)" ]] && echo different)" different
digest=$(openssl dgst -sha256 -r "$work/evidence.bin" | cut -d' ' -f1)
out=$(cli bob upload-evidence "$CASE" "$work/evidence.bin" "" no)
check "the CLI shows the digest of the evidence" "$out" "[$digest]"
check "an unconfirmed digest stops the upload" "$out" 'Digest not confirmed'
check "a different digest stops the upload" "$(cli bob upload-evidence "$CASE" "$work/evidence.bin" "$(printf '0%.0s' {1..64})")" 'not the one of this file'
equals "nothing was uploaded without a confirmed digest" \
    "$(psql_ "select count(*) from evidence_items e join cases c on c.id=e.case_id where c.number='$CASE'")" 0
out=$(cli bob upload-evidence "$CASE" "$work/evidence.bin" "" yes)
check "bob uploads evidence" "$out" '"sizeBytes":1500000'
EV=$(psql_ "select e.id from evidence_items e join cases c on c.id=e.case_id where c.number='$CASE'")
[[ -n $EV ]] || {
    echo "no evidence row"
    exit 1
}
equals "the upload is a signed action, linked to a custody event" \
    "$(psql_ "select count(*) from custody_events ce join signed_actions s on s.id=ce.signed_action_id where ce.evidence_id='$EV' and s.action='evidence_transfer'")" 1
out=$(cli bob download-evidence "$CASE" "$EV" "$work/got.bin")
check "bob downloads it" "$out" 'saved 1500000 bytes'
if cmp -s "$work/got.bin" "$work/evidence.bin"; then
    equals "the downloaded file is identical" ok ok
else
    equals "the downloaded file is identical" different ok
fi
equals "the download is a signed action, stored with its signature" \
    "$(psql_ "select count(*) from signed_actions where evidence_id='$EV' and action='evidence_download' and signer_user_id='$BOB' and length(signature) > 0")" 1
equals "the download is in the audit log" "$(psql_ "select count(*) from audit_log where evidence_id='$EV' and op='download_evidence'")" 1
check "an existing target is not overwritten" "$(cli bob download-evidence "$CASE" "$EV" "$work/got.bin")" 'already exists'
check "check-evidence says ok" "$(cli bob check-evidence "$CASE" "$EV")" '"ok":true'

echo "== access"
out=$(cli charlie download-evidence "$CASE" "$EV" "$work/steal.bin" check-evidence "$CASE" "$EV")
check "an examiner without an assignment cannot download" "$out" '403'
if [[ -e $work/steal.bin ]]; then
    equals "nothing was saved" saved none
else
    equals "nothing was saved" none none
fi
equals "a refused download leaves no signed action" "$(psql_ "select count(*) from signed_actions where evidence_id='$EV' and signer_user_id='$CHARLIE'")" 0
check "bob assigns charlie" "$(cli bob assign-case "$CASE" $CHARLIE)" '200'
out=$(cli bob read-case "$CASE")
check "a manager sees who is assigned to the case" "$out" '"userId":"'$CHARLIE'","active":true'
check "the CLI shows the assignee by name" "$out" "charlie ($CHARLIE)  active"
refute "an examiner does not get the list of people" "$(cli charlie read-case "$CASE")" '"assignments"'
check "charlie downloads after the assignment" "$(cli charlie download-evidence "$CASE" "$EV" "$work/charlie.bin")" 'saved 1500000 bytes'
check "bob ends charlie's access" "$(cli bob remove-case-access "$CASE" $CHARLIE)" '200'
out=$(cli bob read-case "$CASE")
check "the list shows that the access was ended" "$out" '"userId":"'$CHARLIE'","active":false'
check "the CLI says so in words" "$out" "charlie ($CHARLIE)  ENDED"
check "charlie is refused again" "$(cli charlie download-evidence "$CASE" "$EV" "$work/again.bin")" '403'
check "the CLI does not offer a manager command to an examiner" "$(cli charlie assign-case "$CASE" $CHARLIE)" 'only a manager'

echo "== integrity check detects tampering"
file=$logs/evidence/$EV
cp "$file" "$work/original"
printf '\x01' | dd of="$file" bs=1 seek=500 conv=notrunc 2>/dev/null
out=$(cli bob download-evidence "$CASE" "$EV" "$work/bad.bin" check-evidence "$CASE" "$EV")
check "a changed byte is refused (409)" "$out" '409'
check "check-evidence reports the failure" "$out" '"ok":false'
if [[ -e $work/bad.bin ]]; then
    equals "no file is saved from a failed check" saved none
else
    equals "no file is saved from a failed check" none none
fi
cp "$work/original" "$file"
mv "$file" "$work/moved"
check "a missing file is refused" "$(cli bob check-evidence "$CASE" "$EV")" '"ok":false'
mv "$work/moved" "$file"
# the table refuses updates, so a person with database access is simulated by switching its trigger off
tamper() { psql_ "alter table evidence_items disable trigger user; update evidence_items set name='$1' where id='$EV'; alter table evidence_items enable trigger user" >/dev/null; }
tamper renamed.bin
check "a changed record is noticed (HMAC)" "$(cli bob check-evidence "$CASE" "$EV")" '"ok":false'
tamper evidence.bin
check "everything restored: ok again" "$(cli bob check-evidence "$CASE" "$EV")" '"ok":true'
equals "failed checks are recorded" "$(psql_ "select count(*) > 0 from integrity_checks where evidence_id='$EV' and trigger_event='access' and not ok")" t
equals "passed checks are recorded" "$(psql_ "select count(*) > 0 from integrity_checks where evidence_id='$EV' and trigger_event='access' and ok")" t

echo "== raw HTTP to the Case Manager (what a client that skips the CLI could send)"
# The Case Manager trusts the UI server's certificate and a token from the Auth server. Here the test plays both, with
# their local keys, to send requests the CLI never would.
b64() { base64 | tr -d '\n'; }
b64url() { base64 | tr -d '\n=' | tr '+/' '-_'; }
token() { # token <user id> <role>
    local h p
    h=$(printf '{"alg":"RS256","typ":"JWT"}' | b64url)
    p=$(printf '{"iss":"auth-server","aud":"case-manager","sub":"%s","role":"%s","jti":"%s","exp":%d}' "$1" "$2" "$(uuidgen)" $(($(date +%s) + 600)) | b64url)
    printf '%s.%s.%s' "$h" "$p" "$(printf '%s.%s' "$h" "$p" | openssl dgst -sha256 -sign pki/vms/auth-server/jwt-private.pem | b64url)"
}
T_BOB=$(token $BOB manager)
T_CHARLIE=$(token $CHARLIE examiner)
now() { date -u +%Y-%m-%dT%H:%M:%SZ; }
ago() { date -u -v-10M +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -d '10 minutes ago' +%Y-%m-%dT%H:%M:%SZ; }
# statement <evidence> <signer> <time>: the text that is signed (no newline at the end)
statement() { printf 'CBL-SIGNED-ACTION-1\naction=evidence_download\ncase=%s\nevidence=%s\nsigner=%s\ntime=%s\nnonce=%s' "$CASE" "$1" "$2" "$3" "$(openssl rand -hex 16)"; }
# download_body <statement text> <signing user dir>: JSON body, signed with that user's key and certificate
download_body() {
    local f=$work/stmt
    printf '%s' "$1" >"$f"
    printf '{"caseId":"%s","evidenceId":"%s","statement":"%s","signature":"%s","certificate":"%s"}' "$CASE" "$EV" \
        "$(b64 <"$f")" "$(openssl dgst -sha256 -sign "pki/employees/$2/key.pem" "$f" | b64)" \
        "$(openssl x509 -in "pki/employees/$2/cert.pem" -outform DER | b64)"
}
# post <expected status> <name> <token> <path> <body> [machine whose certificate is used, default the UI server]
post() {
    local code machine=${6:-employee-ui-server}
    code=$(curl -s -o "$work/raw.out" -w '%{http_code}' --cert "pki/vms/$machine/cert.pem" --key "pki/vms/$machine/key.pem" \
        --cacert pki/infra-ca/cert.pem -X POST -H 'Content-Type: application/json' -H 'X-Client-Origin: 10.10.90.2' \
        -H "Authorization: Bearer $3" -d "$5" "https://127.0.0.1:9445$4")
    equals "$2" "$code" "$1"
}
signed_downloads() { psql_ "select count(*) from signed_actions where evidence_id='$EV' and action='evidence_download'"; }

post 200 "valid token from the UI server" "$T_BOB" /cases/list '{}'
for machine in employee auth-server key-vault; do
    post 403 "valid token, but the certificate of $machine" "$T_BOB" /cases/list '{}' "$machine"
done

cli bob assign-case "$CASE" $CHARLIE >/dev/null # charlie may read the case again
before=$(signed_downloads)
post 400 "no statement, signature or certificate" "$T_BOB" /cases/download "{\"caseId\":\"$CASE\",\"evidenceId\":\"$EV\"}"
post 400 "garbage instead of base64" "$T_BOB" /cases/download "{\"caseId\":\"$CASE\",\"evidenceId\":\"$EV\",\"statement\":\"!!\",\"signature\":\"!!\",\"certificate\":\"!!\"}"
post 400 "statement for another evidence item" "$T_BOB" /cases/download "$(download_body "$(statement 00000000-0000-4000-8000-000000000000 $BOB "$(now)")" $BOB)"
post 400 "statement signed ten minutes ago" "$T_BOB" /cases/download "$(download_body "$(statement "$EV" $BOB "$(ago)")" $BOB)"
post 403 "signed by charlie, sent as bob" "$T_BOB" /cases/download "$(download_body "$(statement "$EV" $CHARLIE "$(now)")" $CHARLIE)"
post 403 "bob's signature with charlie's certificate" "$T_BOB" /cases/download "$(download_body "$(statement "$EV" $BOB "$(now)")" $BOB | sed "s|\"certificate\":\"[^\"]*\"|\"certificate\":\"$(openssl x509 -in pki/employees/$CHARLIE/cert.pem -outform DER | b64)\"|")"
post 403 "statement changed after it was signed" "$T_BOB" /cases/download "$(download_body "$(statement "$EV" $BOB "$(now)")" $BOB | python3 -c '
import sys,json,base64
d=json.load(sys.stdin); s=base64.b64decode(d["statement"]); d["statement"]=base64.b64encode(s[:-1]+(b"0" if s[-1:]!=b"0" else b"1")).decode(); print(json.dumps(d))')"
openssl req -x509 -newkey rsa:2048 -nodes -keyout "$work/self.key" -out "$work/self.crt" -days 1 -subj "/CN=$BOB" 2>/dev/null
post 403 "self-signed certificate that names bob" "$T_BOB" /cases/download "$(
    f=$work/stmt
    s=$(statement "$EV" $BOB "$(now)")
    printf '%s' "$s" >"$f"
    printf '{"caseId":"%s","evidenceId":"%s","statement":"%s","signature":"%s","certificate":"%s"}' "$CASE" "$EV" "$(b64 <"$f")" "$(openssl dgst -sha256 -sign "$work"/self.key "$f" | b64)" "$(openssl x509 -in "$work"/self.crt -outform DER | b64)"
)"
equals "none of those was accepted or stored" "$(signed_downloads)" "$before"

good=$(download_body "$(statement "$EV" $BOB "$(now)")" $BOB)
post 200 "a correct signed download" "$T_BOB" /cases/download "$good"
if cmp -s "$work/raw.out" "$work/evidence.bin"; then
    equals "and it returns the file" ok ok
else
    equals "and it returns the file" different ok
fi
post 409 "the same request sent again (replay)" "$T_BOB" /cases/download "$good"
post 403 "bob's signed request sent by charlie" "$T_CHARLIE" /cases/download "$good"
equals "exactly one signed download was stored" "$(signed_downloads)" $((before + 1))

charlie_before=$(psql_ "select count(*) from signed_actions where signer_user_id='$CHARLIE' and action='evidence_download' and evidence_id='$EV'")
echo "-- access: a valid signature does not replace the assignment"
cli bob remove-case-access "$CASE" $CHARLIE >/dev/null
post 403 "charlie, signed correctly, but not assigned" "$T_CHARLIE" /cases/download "$(download_body "$(statement "$EV" $CHARLIE "$(now)")" $CHARLIE)"
equals "and nothing new was stored for him" "$(psql_ "select count(*) from signed_actions where signer_user_id='$CHARLIE' and action='evidence_download' and evidence_id='$EV'")" "$charlie_before"
post 401 "no token" "" /cases/download "$good"

echo "-- revoked certificate"
serial=$(openssl x509 -in pki/employees/$BOB/cert.pem -noout -serial | cut -d= -f2 | tr 'A-F' 'a-f' | sed 's/^0*//')
psql_ "insert into revoked_certs (serial, reason) values ('$serial', 'test')" >/dev/null
post 403 "bob's certificate is revoked" "$T_BOB" /cases/download "$(download_body "$(statement "$EV" $BOB "$(now)")" $BOB)"
psql_ "delete from revoked_certs where serial='$serial'" >/dev/null
post 200 "after it is removed from the list" "$T_BOB" /cases/download "$(download_body "$(statement "$EV" $BOB "$(now)")" $BOB)"
post 200 "check-evidence needs no signature" "$T_BOB" /cases/check "{\"caseId\":\"$CASE\",\"evidenceId\":\"$EV\"}"

echo "== replaying a login (sent straight to Auth, as a compromised UI server could)"
# auth <path> <json>: a request to the Auth server with the UI server's certificate; prints the status
auth() {
    curl -s -o "$work/auth.out" -w '%{http_code}' --cert pki/vms/employee-ui-server/cert.pem \
        --key pki/vms/employee-ui-server/key.pem --cacert pki/infra-ca/cert.pem \
        -H 'Content-Type: application/json' -d "$2" "https://127.0.0.1:9444$1"
}
equals "Auth gives a login challenge" "$(auth /challenge '{"username":"bob"}')" 200
nonce=$(sed -n 's/.*"serverNonce":"\([0-9a-f]*\)".*/\1/p' "$work/auth.out")
printf 'CBL-SIGNED-ACTION-1\naction=login\nserver=auth-server\nserver_nonce=%s\nsigner=%s\ntime=%s' \
    "$nonce" "$BOB" "$(now)" >"$work/login.stmt"
login_body=$(printf '{"username":"bob","password":"test","serverNonce":"%s","statement":"%s","signature":"%s","certificate":"%s"}' \
    "$nonce" "$(b64 <"$work/login.stmt")" \
    "$(openssl dgst -sha256 -sign "pki/employees/$BOB/key.pem" "$work/login.stmt" | b64)" \
    "$(openssl x509 -in "pki/employees/$BOB/cert.pem" -outform DER | b64)")
equals "a signed login built by hand is accepted" "$(auth /login "$login_body")" 200
equals "the same login sent again is refused (replay)" "$(auth /login "$login_body")" 401
check "and gets the same answer as any failed login" "$(cat "$work/auth.out")" '"login failed"'

echo "== accounts and the TLS check"
out=$(cli bob list-accounts)
check "a manager lists the accounts" "$out" 'charlie    examiner'
check "the list says whether an account is disabled" "$out" 'examiner  active'
refute "the list shows no password hashes" "$out" 'bcrypt'
charlie_serial=$(openssl x509 -in "$root/pki/employees/$CHARLIE/cert.pem" -noout -serial | cut -d= -f2 | tr A-F a-f | sed 's/^0*//')
check "the list shows the serial a manager revokes by" "$out" "certificate $charlie_serial"
check "an examiner cannot list accounts" "$(cli charlie list-accounts)" 'manager'
check "no-cert-test: served with a certificate, refused without" "$(cli bob no-cert-test)" 'RESULT: ok'

echo "== reading the audit log"
out=$(cli bob audit-log 200 "")
check "a manager reads the audit log" "$out" 'upload_evidence'
check "the audit log says its chain is intact" "$out" 'hash chain of the audit log: intact'
check "an entry shows where the request came from" "$out" 'from 127.0.0.1'
check "an examiner cannot read the audit log" "$(cli charlie audit-log)" 'manager'
check "the log can be limited to one case" "$(cli bob audit-log 5 "$CASE")" "$CASE"

echo "== audit log chain"
equals "the audit log hash chain is intact" "$(psql_ "select count(*) from (select prev_hash, lag(row_hash) over (order by id) as before from audit_log) t where before is not null and prev_hash <> before")" 0

printf '\n%d passed, %d failed\n' "$pass" "$fail"
[[ $fail -eq 0 ]]
