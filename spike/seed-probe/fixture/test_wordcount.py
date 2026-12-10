from wordcount import count_words


def test_counts_repeated_words():
    assert count_words("a b a") == {"a": 2, "b": 1}


def test_keeps_case_and_punctuation():
    assert count_words("A a, a") == {"A": 1, "a,": 1, "a": 1}
