import sys

from wordcount import count_words


def main(argv):
    with open(argv[0]) as f:
        counts = count_words(f.read())
    for word in sorted(counts):
        print(f"{word} {counts[word]}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
