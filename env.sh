# Usage: source env.sh   (like "source venv/bin/activate" in Python)
# Switches this terminal to Java 17 and loads .env if it exists. Ubuntu path; adjust on other systems.
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export PATH="$JAVA_HOME/bin:$PATH"
if [ -f .env ]; then set -a; . ./.env; set +a; fi
java -version 2>&1 | head -1
