# Contributing

Run Android unit tests and Python parser tests before submitting changes:

```bash
./gradlew testDebugUnitTest
python3 -m unittest discover -s tools -p 'test_*.py'
```

Do not commit private recordings, signing credentials, or generated diagnostic serials.
