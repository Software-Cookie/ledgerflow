{{- define "lf.labels" -}}
app.kubernetes.io/part-of: ledgerflow
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ .Chart.Name }}-{{ .Chart.Version }}
{{- end -}}

{{- define "lf.secretName" -}}
{{- if .Values.secrets.existingSecret -}}{{ .Values.secrets.existingSecret }}{{- else -}}{{ .Release.Name }}-secrets{{- end -}}
{{- end -}}

{{- define "lf.image" -}}
{{ .root.Values.image.registry }}/{{ .root.Values.image.owner }}/ledgerflow-{{ .name }}:{{ .root.Values.image.tag }}
{{- end -}}

{{- define "lf.svcUrl" -}}
http://{{ .root.Release.Name }}-{{ .name }}:{{ (index .root.Values.services .name).port }}
{{- end -}}
