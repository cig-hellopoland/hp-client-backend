#!/usr/bin/env python3
"""TST payment diagnostics; optional OAuth-only probe, with no transaction requests."""
import argparse
import json
import re
import subprocess
import sys

CONTAINER = 'hello_poland_tst'
PROPERTIES = '/opt/jboss/wildfly/standalone/deployments/local.runtime.properties'
TST_PROPERTIES_SOURCE = '/srv/hpl/tst/config/hpl-tst.config.properties'

# Use a regular source file: source launchers need not support /dev/stdin.
# This file contains only the fixed probe source, never credentials or tokens.
OAUTH_PROBE_COMMAND = '''set -eu
umask 077
probe_file=$(mktemp /tmp/hp-tpay-oauth-XXXXXX.java)
trap 'rm -f -- "$probe_file"' EXIT HUP INT TERM
cat > "$probe_file"
java --source 21 "$probe_file" --self-test
java --source 21 "$probe_file" "$1"
'''

# The probe uses the container's JDK and Java Properties loader, like the backend.
# No credentials appear in command arguments or source code. Response bodies stay in memory.
OAUTH_PROBE_SOURCE = r'''
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Pattern;
import java.util.*;

class OAuthProbe {
  static final String API = "https://openapi.sandbox.tpay.com";
  static String support(HttpHeaders headers, int status, String body) {
    String ray = headers.firstValue("cf-ray").filter(s->s.matches("[0-9a-fA-F]{16,32}(-[A-Z]{3})?")).orElse("NA");
    String client = "NA";
    boolean cloudflare = headers.firstValue("server").orElse("").equalsIgnoreCase("cloudflare") || !ray.equals("NA");
    if (status == 403 && body.stripLeading().startsWith("<")) {
      String html = body.substring(0, Math.min(body.length(), 65536));
      var rayText = Pattern.compile("(?i)Cloudflare Ray ID:\\s*(?:<strong[^>]*>)?\\s*([0-9a-f]{16,32})\\s*<").matcher(html);
      if (ray.equals("NA") && rayText.find()) {
        ray = rayText.group(1);
        cloudflare = true;
      }
      var ip = Pattern.compile("(?i)\\bid=[\"']cf-footer-ip[\"'][^>]*>\\s*([0-9a-f.:]{2,45})\\s*<").matcher(html);
      if (cloudflare && ip.find()) {
        String literal = ip.group(1);
        if (literal.contains(":") || literal.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) {
          try { InetAddress.getByName(literal); client = literal; }
          catch (UnknownHostException ignored) {}
        }
      }
    }
    return " UTC=" + Instant.now() + " CF_HINT=" + cloudflare + " CF_RAY=" + ray + " IP_IN_PAGE=" + client;
  }
  static String form(String id, String secret) {
    return "client_id=" + URLEncoder.encode(id, StandardCharsets.UTF_8)
        + "&client_secret=" + URLEncoder.encode(secret, StandardCharsets.UTF_8);
  }
  static String summary(String mode, int status, HttpClient.Version version, String type, String body) {
    String format = body.stripLeading().startsWith("<") ? "HTML"
        : body.stripLeading().startsWith("{") ? "JSON_OBJECT" : "OTHER";
    type = type.toLowerCase(Locale.ROOT).split(";", 2)[0].strip();
    if (!Set.of("application/json", "text/html", "text/plain", "application/problem+json").contains(type)) type = "OTHER";
    String lower = body.toLowerCase(Locale.ROOT);
    String oauthError = "UNCLASSIFIED";
    for (String code : List.of("invalid_client", "invalid_request", "unauthorized_client", "invalid_grant")) {
      if (lower.contains("\"" + code + "\"")) oauthError = code.toUpperCase(Locale.ROOT);
    }
    boolean tokenField = body.matches("(?s).*\\\"access_token\\\"\\s*:.*");
    boolean edgePage = lower.contains("access denied") || lower.contains("request blocked")
        || lower.contains("cloudflare") || lower.contains("incapsula") || lower.contains("captcha");
    return mode + ": HTTP=" + status + " PROTOCOL=" + version + " CONTENT_TYPE=" + type
        + " BODY_KIND=" + format + " TOKEN_FIELD_PRESENT=" + tokenField
        + " EDGE_PAGE_HINT=" + edgePage + " OAUTH_ERROR=" + oauthError;
  }
  public static void main(String[] args) {
    try {
      if (args.length == 1 && args[0].equals("--self-test")) {
        var empty = HttpHeaders.of(Map.of(), (a,b)->true);
        var cf = HttpHeaders.of(Map.of("CF-Ray",List.of("0123456789abcdef-WAW")), (a,b)->true);
        String page = "<html>private-secret <span id=\"cf-footer-ip\" class=\"hidden\">192.0.2.9</span></html>";
        String meta = support(cf,403,page);
        if (!meta.contains("CF_RAY=0123456789abcdef-WAW IP_IN_PAGE=192.0.2.9") || meta.contains("private-")) throw new AssertionError();
        if (!support(empty,403,page.replace("192.0.2.9","2001:db8::1") + "Cloudflare Ray ID: <strong>0123456789abcdef</strong>")
              .contains("CF_RAY=0123456789abcdef IP_IN_PAGE=2001:db8::1")) throw new AssertionError();
        if (!support(empty,403,page).contains("CF_RAY=NA IP_IN_PAGE=NA") ||
            !support(cf,200,page).contains("IP_IN_PAGE=NA") ||
            !support(cf,403,page.replace("192.0.2.9","private-token")).contains("IP_IN_PAGE=NA")) throw new AssertionError();
        if (!form("a+b", "c&d=ą").equals("client_id=a%2Bb&client_secret=c%26d%3D%C4%85")) throw new AssertionError();
        String check = summary("OAUTH_FORM", 403, HttpClient.Version.HTTP_2, "text/html; charset=UTF-8",
            "<html>Access denied private-secret private-payer@example.test</html>");
        if (check.contains("private-") || !check.contains("EDGE_PAGE_HINT=true")) throw new AssertionError();
        check = summary("OAUTH_FORM", 200, HttpClient.Version.HTTP_2, "application/json", "{\"access_token\":\"private-token\"}");
        if (check.contains("private-") || !check.contains("TOKEN_FIELD_PRESENT=true")) throw new AssertionError();
        check = summary("OAUTH_FORM", 401, HttpClient.Version.HTTP_2, "application/json", "{\"error\":\"invalid_client\"}");
        if (!check.contains("OAUTH_ERROR=INVALID_CLIENT")) throw new AssertionError();
        System.out.println("OAUTH_PROBE_SELF_TEST: OK");
        return;
      }
      Properties properties = new Properties();
      try (var reader = new InputStreamReader(new FileInputStream(
          "/opt/jboss/wildfly/standalone/deployments/local.runtime.properties"), StandardCharsets.UTF_8)) {
        properties.load(reader);
      }
      if (!API.equals(properties.getProperty("tpay.apiUrl", "").replaceAll("/+$", ""))) {
        System.out.println("OAUTH_PROBE_STOP: sandbox URL required in runtime override"); return;
      }
      String id = properties.getProperty("tpay.clientId", "");
      String secret = properties.getProperty("tpay.clientSecret", "");
      if (id.isBlank() || secret.isBlank()) {
        System.out.println("OAUTH_PROBE_STOP: runtime credentials missing"); return;
      }
      var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
          .followRedirects(HttpClient.Redirect.NEVER).build();
      for (boolean encodedForm : new boolean[]{false, true}) {
        if (encodedForm && !Arrays.asList(args).contains("--both")) break;
        String mode = encodedForm ? "OAUTH_FORM" : "OAUTH_BASIC";
        try {
          var request = HttpRequest.newBuilder(URI.create(API + "/oauth/auth")).timeout(Duration.ofSeconds(15));
          if (encodedForm) {
            request.header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json").POST(HttpRequest.BodyPublishers.ofString(form(id, secret)));
          } else {
            request.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(
                (id + ":" + secret).getBytes(StandardCharsets.UTF_8))).POST(HttpRequest.BodyPublishers.noBody());
          }
          var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
          System.out.println(summary(mode, response.statusCode(), response.version(),
              response.headers().firstValue("Content-Type").orElse(""), response.body())
              + support(response.headers(), response.statusCode(), response.body()));
        } catch (Exception failure) {
          System.out.println(mode + ": FAILED_CLASS=" + failure.getClass().getSimpleName());
          if (failure instanceof InterruptedException) { Thread.currentThread().interrupt(); return; }
        }
      }
    } catch (Exception failure) {
      System.out.println("OAUTH_PROBE_STOP: " + failure.getClass().getSimpleName());
    }
  }
}
'''


def verify_target(identity):
    if identity.get('name') != '/' + CONTAINER:
        raise RuntimeError('STOP: expected the named TST backend container')
    mounts = [mount for mount in identity.get('mounts', []) if mount.get('Destination') == PROPERTIES]
    if len(mounts) != 1 or mounts[0].get('Type') != 'bind' or mounts[0].get('RW') is not False \
            or mounts[0].get('Source') != TST_PROPERTIES_SOURCE:
        raise RuntimeError('STOP: expected the known read-only TST configuration mount')


def run(args, data=None):
    result = subprocess.run(args, input=data, capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=60)
    if result.returncode:
        if data is not None:
            raw = result.stdout + result.stderr
            reason = 'JAVA_LAUNCH_FAILED'
            for label, marker in (
                ('JAVA_NOT_FOUND', 'java: not found'),
                ('JAVA_SOURCE_UNSUPPORTED', 'Unrecognized option: --source'),
                ('JAVA_COMPILER_MISSING', 'jdk.compiler'),
                ('JAVA_VERSION_UNSUPPORTED', 'invalid source release'),
                ('JAVA_SOURCE_ERROR', 'error:'),
                ('TEMP_FILE_DENIED', 'Permission denied'),
                ('JAVA_MEMORY_UNAVAILABLE', 'Could not reserve enough space'),
            ):
                if marker in raw:
                    reason = label
                    break
            raise RuntimeError('OAuth probe startup failed: ' + reason + ' (exit ' + str(result.returncode)
                               + '); raw output omitted')
        raise RuntimeError('Cannot read the named TST container; raw output omitted')
    return result.stdout + result.stderr


def configuration(raw):
    values = {}
    for line in raw.splitlines():
        if not line.strip() or line.lstrip().startswith(('#', '!')):
            continue
        pair = re.match(r'^\s*([^\s=:]+)\s*[=:]\s*(.*)$', line)
        if pair:
            values[pair.group(1)] = pair.group(2).strip().replace('\\:', ':')
    return values


def report_logs(raw):
    found = set()
    for line in raw.splitlines():
        worker = re.search(r'External checkout (\d+) requires review \(([A-Z_]+), ([A-Za-z0-9_.$]+)\)', line)
        if worker:
            found.add('ORDER_' + worker.group(1) + '_REVIEW: stage=' + worker.group(2) + ' exception=' + worker.group(3))
        if 'Testowe zamówienie wymaga sandboxa TPay.' in line:
            found.add('TPAY_SANDBOX_REQUIRED_EXCEPTION_FOUND')
        if 'Nie można rozpocząć płatności dla tego zamówienia.' in line:
            found.add('ORDER_PAYMENT_STATE_EXCEPTION_FOUND')
        price = re.search(r'TPAY createPayment: orderId=(\d+) sightEntries=(-?\d+) orderEntries=(\d+) amount=(\d+)', line)
        if price:
            found.add('ORDER_' + price.group(1) + '_PAYMENT: sightEntries=' + price.group(2) + ' entries=' + price.group(3) + ' amountMinor=' + price.group(4))
        for error in ('java.net.ConnectException', 'java.net.http.HttpTimeoutException',
                      'javax.net.ssl.SSLHandshakeException', 'jakarta.persistence.PersistenceException'):
            if error in line:
                found.add('ERROR_CLASS_IN_TST_LOGS: ' + error)
        # Status codes contain no payer data; they may include other TST orders.
        status = re.search(r'TPAY /(transactions|oauth/auth) status=(\d{3})\b', line)
        if status:
            found.add('TPAY_HTTP_STATUS_IN_TST_LOGS: endpoint=' + status.group(1) + ' status=' + status.group(2))
        missing_token = re.search(r'TPAY oauth missing access_token; status=(\d{3})\b', line)
        if missing_token:
            found.add('TPAY_OAUTH_MISSING_TOKEN_IN_TST_LOGS: status=' + missing_token.group(1))
        cause = re.search(r'Caused by:\s+([A-Za-z0-9_.$]+(?:Exception|Error))\b', line)
        if cause:
            found.add('CAUSE_CLASS_IN_TST_LOGS: ' + cause.group(1))
        frame = re.search(r'\bat\s+([A-Za-z0-9_.$/-]+(?:OrderService|TPayClient|BiledoTicketAdapter|ExternalCheckoutWorker)[A-Za-z0-9_.$]*\([A-Za-z0-9_.$]+\.java:\d+\))', line)
        if frame:
            found.add('PAYMENT_STACK_FRAME_IN_TST_LOGS: ' + frame.group(1))
    for message in sorted(found):
        print(message)
    if not found:
        print('NO_MATCHING_LOG_SUMMARY: the current container may have rotated or older logs')


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--probe-oauth', action='store_true',
                        help='Compare two sandbox OAuth requests only; never create a transaction')
    mode.add_argument('--probe-support', action='store_true',
                      help='Single sandbox OAuth Basic request with redacted support metadata')
    args = parser.parse_args(argv)
    print('PAYMENT_DIAGNOSTIC_VERSION: 20261213-r5')
    try:
        run(['docker', 'info'])
        docker = ['docker']
    except RuntimeError:
        docker = ['sudo', '-n', 'docker']
    identity = json.loads(run([*docker, 'inspect', '--type', 'container', '--format',
        '{"name":{{json .Name}},"mounts":{{json .Mounts}}}', CONTAINER]))
    verify_target(identity)
    print('TST_CONTAINER_AND_CONFIG_MOUNT: OK')
    values = configuration(run([*docker, 'exec', CONTAINER, 'cat', PROPERTIES]))
    database = values.get('jakarta.persistence.jdbc.database')
    if database is not None and database != 'hellopoland_tst':
        raise RuntimeError('STOP: runtime override explicitly names a different database')
    print('TST_DATABASE_IN_RUNTIME_OVERRIDE:', 'NOT_SPECIFIED' if database is None else 'YES')
    api = values.get('tpay.apiUrl')
    print('RUNTIME_OVERRIDE_TPAY_SANDBOX_URL:', 'MISSING' if api is None else
          'YES' if api.rstrip('/') == 'https://openapi.sandbox.tpay.com' else 'NO')
    for key in ('tpay.clientId', 'tpay.clientSecret'):
        print(key + ' configured in runtime override:', 'YES' if values.get(key) else 'NO')
    if args.probe_oauth or args.probe_support:
        if api is None or api.rstrip('/') != 'https://openapi.sandbox.tpay.com':
            raise RuntimeError('STOP: OAuth probe requires the sandbox URL in the verified runtime override')
        probe_mode = '--basic' if args.probe_support else '--both'
        output = run([*docker, 'exec', '-i', CONTAINER, 'sh', '-c', OAUTH_PROBE_COMMAND, 'sh', probe_mode], OAUTH_PROBE_SOURCE)
        lines = [line for line in output.splitlines() if line.startswith(('OAUTH_BASIC:', 'OAUTH_FORM:', 'OAUTH_PROBE_STOP:', 'OAUTH_PROBE_SELF_TEST:'))]
        if not lines:
            raise RuntimeError('OAuth probe unavailable; raw Java output omitted')
        for line in lines:
            print(line)
        print('Scope: sandbox OAuth endpoint only. No orders, transactions, payoffs or refunds requested.')
        return
    report_logs(run([*docker, 'logs', '--since', '60m', '--tail', '15000', CONTAINER]))
    print('Scope: named TST runtime override and selected log metadata. No reservation or payment requests performed.')


if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, OSError, ValueError, subprocess.TimeoutExpired) as failure:
        sys.exit(str(failure) if isinstance(failure, RuntimeError) else 'Read failed; raw output omitted')
