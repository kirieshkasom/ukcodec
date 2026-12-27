JAVA_HOME ?= $(shell java -XshowSettings:properties -version 2>&1 | sed -n "s/^ *java\.home = //p")
JDK = $(JAVA_HOME)/bin
JAVAC = "$(JDK)/javac" -encoding UTF-8
JAR = "$(JDK)/jar" --create --date=2025-01-01T00:00:00Z
JNI = -Ibuild -I"$(JAVA_HOME)/include" -I"$(JAVA_HOME)/include/linux"
USX = -O3 -std=gnu11 -fPIC -DUNISHOX_API_WITH_OUTPUT_LEN=1 -Ivendor/unishox2

ukcodec.jar: $(wildcard src/*.java)
	mkdir -p build/codec
	$(JAVAC) --release 21 -d build/codec $^
	$(JAR) --file $@ --main-class UkrainianCodec -C build/codec .

.PHONY: benchmark test
benchmark: build/measure.jar build/dense.jar build/libukzstd.so build/libukusx.so

build/dense.jar: $(wildcard bench/dense/*.java)
	mkdir -p build/dense
	$(JAVAC) --release 21 -d build/dense $^
	$(JAR) --file $@ --main-class UkrainianCodec -C build/dense .

build/measure.jar: $(wildcard bench/java/*.java) ukcodec.jar
	$(JAVAC) -cp ukcodec.jar -h build -d build/bench bench/java/*.java
	printf 'Premain-Class: Memory\n' > build/agent.mf
	$(JAR) --file $@ --manifest build/agent.mf -C build/bench Memory.class

build/libukzstd.so: bench/zstd.cpp build/measure.jar
	$(CXX) -O3 -std=c++17 -fPIC -shared $(JNI) $< -lzstd -o $@

build/unishox2.o: vendor/unishox2/unishox2.c vendor/unishox2/unishox2.h
	mkdir -p build
	$(CC) $(USX) -c $< -o $@

# include Unishox's static tables in the memory measurements
build/libukusx.so: bench/unishox_bridge.c build/unishox2.o build/measure.jar
	bytes=$$(size -A build/unishox2.o | awk '/^\.(data|bss|rodata)/ {sum+=$$2} END {print sum}'); \
	$(CC) $(USX) $(JNI) -DUSX_DATA_BYTES=$$bytes -shared $< build/unishox2.o -o $@

test: benchmark
	"$(JDK)/java" -cp ukcodec.jar:build/bench SelfTest models/*.uk
	"$(JDK)/java" --enable-native-access=ALL-UNNAMED -Djava.library.path=build -cp ukcodec.jar:build/bench CacheAndNativeTest
