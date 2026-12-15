{{/*
JobCopilot — Common Helm helper templates
JobCopilot — 通用 Helm 辅助模板
*/}}

{{/*
Expand the name of the chart.
*/}}
{{- define "jobcopilot.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
Create a default fully qualified app name.
We truncate at 63 chars because some Kubernetes name fields are limited to this (by the DNS naming spec).
If release name contains chart name it will be used as a full name.
*/}}
{{- define "jobcopilot.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- $name := default .Chart.Name .Values.nameOverride }}
{{- if contains $name .Release.Name }}
{{- .Release.Name | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}
{{- end }}

{{/*
Create chart name and version as used by the chart label.
*/}}
{{- define "jobcopilot.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
Common labels
*/}}
{{- define "jobcopilot.labels" -}}
helm.sh/chart: {{ include "jobcopilot.chart" . }}
{{ include "jobcopilot.selectorLabels" . }}
{{- if .Chart.AppVersion }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}

{{/*
Selector labels
*/}}
{{- define "jobcopilot.selectorLabels" -}}
app.kubernetes.io/name: {{ include "jobcopilot.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{/*
Create the name of the service account to use
*/}}
{{- define "jobcopilot.serviceAccountName" -}}
{{- if .Values.serviceAccount.create }}
{{- default (include "jobcopilot.fullname" .) .Values.serviceAccount.name }}
{{- else }}
{{- default "default" .Values.serviceAccount.name }}
{{- end }}
{{- end }}

{{/*
Secret name reference
*/}}
{{- define "jobcopilot.secretName" -}}
{{- if .Values.secrets.existingSecret }}
{{- .Values.secrets.existingSecret }}
{{- else }}
{{- include "jobcopilot.fullname" . }}-secrets
{{- end }}
{{- end }}

{{/*
Namespace helper
*/}}
{{- define "jobcopilot.namespace" -}}
{{- .Values.namespace.name | default .Release.Namespace }}
{{- end }}

{{/*
PostgreSQL labels
*/}}
{{- define "jobcopilot.postgres.labels" -}}
{{ include "jobcopilot.labels" . }}
app.kubernetes.io/component: postgres
{{- end }}

{{/*
RabbitMQ labels
*/}}
{{- define "jobcopilot.rabbitmq.labels" -}}
{{ include "jobcopilot.labels" . }}
app.kubernetes.io/component: rabbitmq
{{- end }}

{{/*
Redis labels
*/}}
{{- define "jobcopilot.redis.labels" -}}
{{ include "jobcopilot.labels" . }}
app.kubernetes.io/component: redis
{{- end }}

{{/*
MinIO labels
*/}}
{{- define "jobcopilot.minio.labels" -}}
{{ include "jobcopilot.labels" . }}
app.kubernetes.io/component: minio
{{- end }}

{{/*
Backend labels
*/}}
{{- define "jobcopilot.backend.labels" -}}
{{ include "jobcopilot.labels" . }}
app.kubernetes.io/component: backend
{{- end }}

{{/*
AI Service labels
*/}}
{{- define "jobcopilot.ai-service.labels" -}}
{{ include "jobcopilot.labels" . }}
app.kubernetes.io/component: ai-service
{{- end }}

{{/*
AI Worker labels
*/}}
{{- define "jobcopilot.ai-worker.labels" -}}
{{ include "jobcopilot.labels" . }}
app.kubernetes.io/component: ai-worker
{{- end }}

{{/*
Frontend labels
*/}}
{{- define "jobcopilot.frontend.labels" -}}
{{ include "jobcopilot.labels" . }}
app.kubernetes.io/component: frontend
{{- end }}

{{/*
Egress rule that lets AI pods reach external LLM providers. Without it the default-deny egress
policy blocks every call. Empty ports disable the rule; cidrs narrow the destinations.
*/}}
{{- define "jobcopilot.llmEgressRule" -}}
{{- $rule := .Values.networkPolicy.llmEgress -}}
{{- if $rule.ports -}}
- {{- if $rule.cidrs }}
  to:
    {{- range $rule.cidrs }}
    - ipBlock:
        cidr: {{ . | quote }}
    {{- end }}
  {{- end }}
  ports:
    {{- range $rule.ports }}
    - protocol: TCP
      port: {{ . }}
    {{- end }}
{{- end -}}
{{- end -}}

{{/*
Init container that holds an application pod until the in-chart dependencies it names accept
connections. External services are not waited for. Call with (dict "root" . "needs" (list ...)).
*/}}
{{- define "jobcopilot.waitForDependencies" -}}
{{- $root := .root -}}
{{- $ports := dict "postgres" 5432 "rabbitmq" 5672 "redis" 6379 "minio" 9000 -}}
{{- $targets := list -}}
{{- range .needs -}}
{{- if and (eq $root.Values.global.infraMode "embedded") (index $root.Values .).enabled -}}
{{- $targets = append $targets (printf "%s-%s:%d" (include "jobcopilot.fullname" $root) . (int (index $ports .))) -}}
{{- end -}}
{{- end -}}
{{- if $targets -}}
initContainers:
  # A pod that starts before its dependencies crashes and is restarted; wait instead.
  - name: wait-for-dependencies
    image: public.ecr.aws/docker/library/busybox:1.36
    command:
      - sh
      - -c
      - |
        for target in {{ join " " $targets }}; do
          until nc -z -w 2 "${target%:*}" "${target#*:}"; do
            echo "waiting for $target"
            sleep 2
          done
        done
    securityContext:
      runAsNonRoot: true
      runAsUser: 65534
      allowPrivilegeEscalation: false
      capabilities:
        drop:
          - ALL
{{- end -}}
{{- end }}

{{/*
Upload and model object store: the in-chart MinIO unless an endpoint is named.
*/}}
{{- define "jobcopilot.minioEndpoint" -}}
{{- default (printf "http://%s-minio:9000" (include "jobcopilot.fullname" .)) .Values.aiService.minioEndpoint -}}
{{- end -}}

{{/*
Broker address for every client, from one source. Call with (dict "root" . "host" "X_HOST" "port" "X_PORT").
*/}}
{{- define "jobcopilot.brokerEnv" -}}
{{- $root := .root -}}
{{- $host := printf "%s-rabbitmq" (include "jobcopilot.fullname" $root) -}}
{{- $port := "5672" -}}
{{- if eq $root.Values.global.infraMode "managed" -}}
{{- $host = $root.Values.backend.managed.rabbitmqHost -}}
{{- $port = toString $root.Values.backend.managed.rabbitmqPort -}}
{{- end -}}
- name: {{ .host }}
  value: {{ $host | quote }}
- name: {{ .port }}
  value: {{ $port | quote }}
{{- end -}}

{{/*
Egress to managed services, only in managed mode. Call with (dict "root" . "needs" (list ...)).
*/}}
{{- define "jobcopilot.managedEgress" -}}
{{- $root := .root -}}
{{- if eq $root.Values.global.infraMode "managed" -}}
{{- $ports := dict "postgres" $root.Values.networkPolicy.managed.postgres.port "rabbitmq" $root.Values.backend.managed.rabbitmqPort "redis" $root.Values.backend.managed.redisPort "minio" $root.Values.networkPolicy.managed.minio.port -}}
{{- range .needs }}
- to:
    {{- toYaml (index $root.Values.networkPolicy.managed .).peers | nindent 4 }}
  ports:
    - protocol: TCP
      port: {{ int (index $ports .) }}
{{- end -}}
{{- end -}}
{{- end -}}
