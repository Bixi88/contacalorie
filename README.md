# Energino Calorie

App Android personale per il conteggio calorie, stile FatSecret/Samsung Health.
Catalogo locale offline (Open Food Facts Italia + OpenNutrition, licenza ODbL),
ricerca istantanea con ranking, diario, editor alimenti personali, storico con calendario.

Codice a barre in-app (Camera2 + ZXing core in `libs/`) e foto del pasto con
Groq Qwen vision (`qwen/qwen3.8-27b`, piano gratuito). La chiave Groq arriva
dal Secret GitHub `GROQ_API_KEY` iniettato da `build.sh` nell'asset generato
`assets/groq.properties` (in `.gitignore`, mai nel repo); in alternativa si
inserisce a mano dal menu dell'app (tre puntini → Chiave Groq) e resta in
`diary.db` sul telefono.
