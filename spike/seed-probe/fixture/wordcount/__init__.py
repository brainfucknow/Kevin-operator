"""Count words in text."""


def count_words(text):
    """Return a dict of word -> count. Words are split on whitespace, case kept."""
    counts = {}
    for word in text.split():
        counts[word] = counts.get(word, 0) + 1
    return counts
