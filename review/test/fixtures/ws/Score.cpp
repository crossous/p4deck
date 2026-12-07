int Score::Add(int Points)
{
    Combo = Points > 0 ? Combo + 1 : 0;
    Total += Points * (1 + Combo / 10);
    return Total;
}
