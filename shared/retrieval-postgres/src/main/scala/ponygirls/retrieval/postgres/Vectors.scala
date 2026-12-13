package ponygirls.retrieval.postgres

object Vectors {
  def sql(values: List[Double], n: Int): String = { ponygirls.retrieval.Vectors.validate(values,n); values.mkString("[",",","]") }
}
