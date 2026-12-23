package com.reservation.storage.rdb.product

import com.reservation.domain.product.BookingProductOption
import com.reservation.domain.product.Product
import com.reservation.domain.product.ProductRepository
import com.reservation.domain.product.ProductType
import com.reservation.storage.rdb.product.option.ProductOptionJpaRepository
import org.springframework.stereotype.Repository

@Repository
class ProductCoreRepository(
    private val productJpaRepository: ProductJpaRepository,
    private val productOptionJpaRepository: ProductOptionJpaRepository,
) : ProductRepository {
    override fun findById(id: Long): Product? = productJpaRepository.findById(id).orElse(null)?.toDomain()

    override fun findBookingOptionById(productOptionId: Long): BookingProductOption? {
        val row = productOptionJpaRepository.findBookingOption(productOptionId, ProductType.BOOKING) ?: return null
        return BookingProductOption(
            product = row.product.toDomain(),
            option = row.option.toDomain(),
            schedule = row.schedule.toDomain(),
        )
    }
}
